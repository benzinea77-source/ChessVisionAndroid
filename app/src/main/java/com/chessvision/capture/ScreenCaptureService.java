package com.chessvision.capture;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.chessvision.R;
import com.chessvision.engine.StockfishEngine;
import com.chessvision.overlay.ArrowOverlayView;
import com.chessvision.overlay.FloatingPanel;
import com.chessvision.overlay.OverlayService;
import com.chessvision.util.Prefs;
import com.chessvision.util.Side;
import com.chessvision.vision.BoardDetector;
import com.chessvision.vision.FenBuilder;
import com.chessvision.vision.MoveAnalyzer;
import com.chessvision.vision.PieceClassifier;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ScreenCaptureService extends Service {

    private static final String TAG = "CV/Capture";
    private static final String CHANNEL_ID = "chessvision_capture";

    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";
    public static final String EXTRA_USER_SIDE   = "user_side";
    public static final String ACTION_STOP       = "com.chessvision.STOP";

    private static final int[]   ARROW_COLORS = { 0xFF00C853, 0xFFFFB300, 0xFF29B6F6 };
    private static final float[] ARROW_WIDTHS = { 18f, 13f, 10f };
    private static final long    SAMPLE_PERIOD_MS = 500;
    private static final int     LOST_BOARD_THRESHOLD = 8;
    private static final int     MAX_AUTO_PLAY_ATTEMPTS = 3;
    private static final long    AUTO_PLAY_RETRY_MS = 2000L;

    private MediaProjection projection;
    private VirtualDisplay   virtualDisplay;
    private ImageReader      reader;
    private HandlerThread    workerThread;
    private Handler          worker;

    private StockfishEngine  engine;
    private volatile boolean engineReady;
    private boolean engineRestartScheduled;
    private PieceClassifier  classifier;

    private int captureW, captureH, density;
    private int screenW, screenH;
    private float capToScreenX = 1f, capToScreenY = 1f;
    private volatile boolean busy = false;
    private volatile boolean paused = false;

    private Side userSide = Side.WHITE;

    private char[][] confirmedGrid;
    private char[][] candidateGrid;
    private int candidateRepeats;
    private Side observedStm = Side.WHITE;
    private String lastEngineFen = "";
    private String lastEngineUci = "";
    private List<StockfishEngine.Pv> lastPvs = new ArrayList<>();
    private String lastDisplayedArrowFen = "";
    private String lastOpponentMoveText = "";
    private String autoPlayFen = "";
    private int autoPlayAttempts = 0;
    private long autoPlayAt = 0L;
    private int lostBoardCount = 0;
    private boolean whiteKingSide = true, whiteQueenSide = true;
    private boolean blackKingSide = true, blackQueenSide = true;
    private String enPassantTarget = "-";
    private int halfmoveClock = 0, fullmoveNumber = 1;
    private BoardDetector.Board lastKnownBoard;
    private List<ArrowOverlayView.Arrow> currentArrows = new ArrayList<>();

    @Nullable @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent == null || (intent.getAction() == null && !intent.hasExtra(EXTRA_RESULT_DATA))) {
            // The system restarted the service without a projection grant.
            stopSelf();
            return START_NOT_STICKY;
        }

        startInForeground();

        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        String sideStr = intent.getStringExtra(EXTRA_USER_SIDE);
        if (sideStr == null) sideStr = Prefs.userSide(this);
        userSide = "b".equals(sideStr) ? Side.BLACK : Side.WHITE;

        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, data);
        if (projection == null) {
            Log.e(TAG, "MediaProjection acquisition failed");
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { stopSelf(); }
        }, null);

        workerThread = new HandlerThread("oc-worker", Thread.NORM_PRIORITY);
        workerThread.start();
        worker = new Handler(workerThread.getLooper());

        engine = new StockfishEngine();
        classifier = new PieceClassifier();

        worker.post(() -> {
            try {
                engine.start(getApplicationContext());
                engineReady = true;
                panelStatus("Engine ready · playing as " + userSide);
            } catch (Exception e) {
                Log.e(TAG, "engine start failed", e);
                engineReady = false;
                panelStatus("Engine startup failed · retrying");
                scheduleEngineRestart();
            }
        });

        setupVirtualDisplay();
        wirePanel();
        worker.postDelayed(sampleLoop, 1000);
        panelStatus("Starting as " + userSide);
        return START_STICKY;
    }

    private void wirePanel() {
        new Handler(getMainLooper()).postDelayed(() -> {
            FloatingPanel p = OverlayService.panel();
            if (p != null) {
                p.placeBottomLeft(screenW, screenH);
                p.setUserSide(userSide);
                p.setAutoPlay(Prefs.autoPlay(getApplicationContext()));
                p.setListener(new FloatingPanel.Listener() {
                    @Override public void onPauseToggle(boolean isPaused) {
                        paused = isPaused;
                        if (isPaused) {
                            OverlayService.clearAll();
                            panelStatus("Paused");
                        } else {
                            lastEngineFen = "";
                            lastDisplayedArrowFen = "";
                            resetAutoPlayState();
                            candidateGrid = null;
                            candidateRepeats = 0;
                            if (worker != null) worker.post(() -> drainReader());
                            panelStatus("Resumed");
                        }
                    }
                    @Override public void onAutoPlayToggle(boolean enabled) {
                        resetAutoPlayState();
                        if (!enabled) {
                            panelStatus("Auto play off");
                        } else if (AutoPlayAccessibilityService.isConnected()) {
                            panelStatus("Auto play on");
                        } else if (AutoPlayAccessibilityService.isEnabled(getApplicationContext())) {
                            panelStatus("Auto play on · waiting for accessibility");
                        } else {
                            panelStatus("Auto play needs Accessibility permission");
                        }
                    }
                    @Override public void onStop() { stopSelf(); }
                    @Override public void onRecalibrate() {
                        classifier.reset();
                        resetGameState();
                        OverlayService.clearAll();
                        panelStatus("Recalibrating · show starting position");
                    }
                    @Override public void onSideChange(Side newSide) {
                        userSide = newSide;
                        Prefs.setUserSide(getApplicationContext(),
                                newSide == Side.BLACK ? "b" : "w");
                        if (classifier.isTrained() && classifier.bootstrapSide() != newSide) {
                            classifier.reset();
                            resetGameState();
                            OverlayService.clearAll();
                            panelStatus("Switched to " + newSide + " · recalibrate");
                        } else {
                            lastEngineFen = "";
                            lastDisplayedArrowFen = "";
                            resetAutoPlayState();
                            observedStm = newSide;
                            panelStatus("Now playing " + newSide);
                        }
                    }
                });
            }
        }, 400);
    }

    private void resetFenHistory() {
        whiteKingSide = true;
        whiteQueenSide = true;
        blackKingSide = true;
        blackQueenSide = true;
        enPassantTarget = "-";
        halfmoveClock = 0;
        fullmoveNumber = 1;
    }

    private String castlingRightsFen() {
        StringBuilder rights = new StringBuilder();
        if (whiteKingSide) rights.append('K');
        if (whiteQueenSide) rights.append('Q');
        if (blackKingSide) rights.append('k');
        if (blackQueenSide) rights.append('q');
        return rights.length() == 0 ? "-" : rights.toString();
    }

    private char[][] canonicalGrid(char[][] grid) {
        return classifier != null && classifier.bootstrapSide() == Side.BLACK
                ? FenBuilder.flip(grid) : grid;
    }

    private void updateFenHistory(char[][] beforeScreen, char[][] afterScreen, Side mover) {
        if (beforeScreen == null || afterScreen == null || mover == null) return;
        char[][] before = canonicalGrid(beforeScreen);
        char[][] after = canonicalGrid(afterScreen);
        boolean white = mover == Side.WHITE;
        int fromR = -1, fromF = -1, toR = -1, toF = -1;
        int fromCount = 0, toCount = 0;
        boolean pawnMove = false, capture = false;

        for (int r = 0; r < 8; r++) for (int file = 0; file < 8; file++) {
            char oldPiece = before[r][file] == 0 ? '.' : before[r][file];
            char newPiece = after[r][file] == 0 ? '.' : after[r][file];
            if (oldPiece == newPiece) continue;
            if (oldPiece != '.' && Character.isUpperCase(oldPiece) == white) {
                fromR = r; fromF = file; fromCount++;
                if (Character.toLowerCase(oldPiece) == 'p') pawnMove = true;
                if (oldPiece == 'K') { whiteKingSide = false; whiteQueenSide = false; }
                if (oldPiece == 'k') { blackKingSide = false; blackQueenSide = false; }
                if (oldPiece == 'R') {
                    if (r == 7 && file == 0) whiteQueenSide = false;
                    if (r == 7 && file == 7) whiteKingSide = false;
                }
                if (oldPiece == 'r') {
                    if (r == 0 && file == 0) blackQueenSide = false;
                    if (r == 0 && file == 7) blackKingSide = false;
                }
            }
            if (newPiece != '.' && Character.isUpperCase(newPiece) == white) {
                toR = r; toF = file; toCount++;
            }
            if (oldPiece != '.' && Character.isUpperCase(oldPiece) != white) capture = true;
            if ((oldPiece == 'R' && r == 7 && (file == 0 || file == 7))
                    || (oldPiece == 'r' && r == 0 && (file == 0 || file == 7))) {
                if (oldPiece == 'R') {
                    if (r == 7 && file == 0) whiteQueenSide = false;
                    if (r == 7 && file == 7) whiteKingSide = false;
                } else {
                    if (r == 0 && file == 0) blackQueenSide = false;
                    if (r == 0 && file == 7) blackKingSide = false;
                }
            }
        }

        enPassantTarget = "-";
        if (pawnMove && fromCount == 1 && toCount == 1 && Math.abs(toR - fromR) == 2) {
            int middleRank = 8 - ((fromR + toR) / 2);
            enPassantTarget = "abcdefgh".charAt(fromF) + Integer.toString(middleRank);
        }
        halfmoveClock = pawnMove || capture ? 0 : halfmoveClock + 1;
        if (!white) fullmoveNumber++;
    }

    private void resetAutoPlayState() {
        autoPlayFen = "";
        autoPlayAttempts = 0;
        autoPlayAt = 0L;
    }

    private void resetGameState() {
        resetFenHistory();
        confirmedGrid = null;
        candidateGrid = null;
        candidateRepeats = 0;
        lastEngineFen = "";
        lastEngineUci = "";
        lastPvs = new ArrayList<>();
        lastDisplayedArrowFen = "";
        observedStm = Side.WHITE;
        currentArrows.clear();
        lastOpponentMoveText = "";
        resetAutoPlayState();
    }

    private final Runnable sampleLoop = new Runnable() {
        @Override public void run() {
            try { if (!paused) sampleOnce(); else drainReader(); }
            catch (Throwable t) { Log.e(TAG, "sample error", t); }
            if (worker != null) worker.postDelayed(this, SAMPLE_PERIOD_MS);
        }
    };

    private void drainReader() {
        if (reader == null) return;
        while (true) {
            Image im;
            try { im = reader.acquireNextImage(); }
            catch (Exception e) { break; }
            if (im == null) break;
            im.close();
        }
    }

    private void sampleOnce() {
        if (busy || reader == null) return;
        Image img;
        try { img = reader.acquireLatestImage(); }
        catch (Exception e) { return; }
        if (img == null) return;
        busy = true;
        Bitmap bmp = null;
        try {
            bmp = imageToBitmap(img);
            img.close();
            img = null;

            BoardDetector.Board board = BoardDetector.locate(bmp);

            if (board == null) {
                lostBoardCount++;
                if (lostBoardCount < LOST_BOARD_THRESHOLD) {
                    if (lostBoardCount == 1) panelStatus("Looking for board…");
                    return;
                }
                panelStatus("Board lost (" + lostBoardCount + ")");
                OverlayService.clearAll();
                return;
            }
            lostBoardCount = 0;
            lastKnownBoard = board;
            Rect screenBounds = boardBoundsOnScreen(board);
            OverlayService.setBoardBounds(screenBounds);

            if (!engineReady) {
                panelStatus("Board found · waiting for engine");
                return;
            }

            if (!classifier.isTrained()) {
                boolean ok = classifier.tryBootstrap(bmp, board);
                if (!ok) {
                    panelStatus("Show STARTING position to calibrate");
                    OverlayService.setBoardFrameColor(0x66FFB300);
                    return;
                }
                Side detected = classifier.bootstrapSide();
                if (detected != userSide) {
                    classifier.reset();
                    panelStatus("Board shows " + detected + " — flip or change colour");
                    OverlayService.setBoardFrameColor(0x66D32F2F);
                    return;
                }
                OverlayService.setBoardFrameColor(0x6600C853);
                confirmedGrid = startingGridFor(userSide);
                resetFenHistory();
                observedStm = Side.WHITE;
                candidateGrid = null;
                candidateRepeats = 0;
                panelStatus("Calibrated · you play " + userSide);
                if (observedStm == userSide) {
                    queryEngineAndRender(board, bmp);
                } else {
                    panelStatus(observedStm + "'s turn — waiting");
                }
                return;
            }

            char[][] grid = classifier.classifyBoard(bmp, board);
            if (grid == null) return;

            grid = repairWithMoveLogic(confirmedGrid, grid);

            if (gridsEqual(grid, confirmedGrid)) {
                candidateGrid = null;
                candidateRepeats = 0;
                classifier.commitConfirmed(confirmedGrid, bmp, board);

                if (observedStm == userSide && !lastEngineFen.equals(fenOf(confirmedGrid))) {
                    queryEngineAndRender(board, bmp);
                } else if (observedStm == userSide) {
                    repushCurrentArrows(board);
                    panelStatus("Your move (ready)");
                    scheduleAutoPlay(fenOf(confirmedGrid), lastEngineUci, board);
                } else {
                    OverlayService.clearArrowsOnly();
                    panelStatus(observedStm + "'s turn — waiting");
                }
                return;
            }

            if (!gridsEqual(grid, candidateGrid)) {
                candidateGrid = grid;
                candidateRepeats = 1;
                panelStatus("Saw change…");
                return;
            }
            candidateRepeats++;

            if (candidateRepeats < 2) {
                panelStatus("Saw change… confirming");
                return;
            }

            MoveAnalyzer.Result m = MoveAnalyzer.analyze(confirmedGrid, grid);
            Log.i(TAG, "Move attempt: kind=" + m.kind + " mover=" + m.mover
                    + " changes=" + m.changeCount);

            if (m.kind == MoveAnalyzer.Kind.UNKNOWN || m.mover == null) {
                if (candidateRepeats >= 5) {
                    char[][] forced = forceValidGrid(grid);
                    if (forced != null) {
                        confirmedGrid = forced;
                        whiteKingSide = whiteQueenSide = false;
                        blackKingSide = blackQueenSide = false;
                        enPassantTarget = "-";
                        halfmoveClock = 0;
                        classifier.commitConfirmed(confirmedGrid, bmp, board);
                        observedStm = userSide;
                        candidateGrid = null;
                        candidateRepeats = 0;
                        panelStatus("Forced re-sync");
                        if (observedStm == userSide) queryEngineAndRender(board, bmp);
                    } else {
                        panelStatus("Position unclear · " + m.changeCount + " changed");
                    }
                } else {
                    panelStatus("Unclear change · " + m.changeCount + " sq");
                }
                return;
            }

            FenBuilder.Validation v = FenBuilder.validate(
                    classifier.bootstrapSide() == Side.BLACK ? FenBuilder.flip(grid) : grid);
            if (!v.ok) {
                panelStatus("Position invalid (" + v.reason + ") · keeping previous");
                return;
            }

            String detectedMove = moveTextFromDiff(confirmedGrid, grid, m.mover);

            updateFenHistory(confirmedGrid, grid, m.mover);
            if (m.mover != userSide && detectedMove != null) {
                lastOpponentMoveText = detectedMove;
            }
            confirmedGrid = grid;
            classifier.commitConfirmed(confirmedGrid, bmp, board);
            observedStm = m.mover == Side.WHITE ? Side.BLACK : Side.WHITE;
            candidateGrid = null;
            candidateRepeats = 0;

            panelStatus((m.mover == userSide ? "You played " : "Bot played ")
                    + (detectedMove == null ? m.kind.toString() : detectedMove));

            if (observedStm == userSide) {
                queryEngineAndRender(board, bmp);
            } else {
                OverlayService.clearArrowsOnly();
                currentArrows.clear();
                lastDisplayedArrowFen = "";
                panelStatus(observedStm + "'s turn — waiting");
                panelEval("");
            }
        } catch (Exception e) {
            Log.w(TAG, "loop iter failed: " + e.getMessage(), e);
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            if (img != null) try { img.close(); } catch (Exception ignored) {}
            busy = false;
        }
    }

    private String moveTextFromDiff(char[][] beforeScreen, char[][] afterScreen, Side mover) {
        if (beforeScreen == null || afterScreen == null || mover == null) return null;
        char[][] before = canonicalGrid(beforeScreen);
        char[][] after = canonicalGrid(afterScreen);
        int fromR = -1, fromF = -1, toR = -1, toF = -1;
        int kingFromR = -1, kingFromF = -1, kingToR = -1, kingToF = -1;
        boolean white = mover == Side.WHITE;
        for (int r = 0; r < 8; r++) for (int file = 0; file < 8; file++) {
            char oldPiece = before[r][file] == 0 ? '.' : before[r][file];
            char newPiece = after[r][file] == 0 ? '.' : after[r][file];
            if (oldPiece == newPiece) continue;
            if (oldPiece != '.' && Character.isUpperCase(oldPiece) == white
                    && (newPiece == '.' || Character.isUpperCase(newPiece) != white
                    || newPiece != oldPiece)) {
                fromR = r; fromF = file;
                if (Character.toLowerCase(oldPiece) == 'k') {
                    kingFromR = r; kingFromF = file;
                }
            }
            if (newPiece != '.' && Character.isUpperCase(newPiece) == white
                    && (oldPiece == '.' || Character.isUpperCase(oldPiece) != white
                    || newPiece != oldPiece)) {
                toR = r; toF = file;
                if (Character.toLowerCase(newPiece) == 'k') {
                    kingToR = r; kingToF = file;
                }
            }
        }
        if (kingFromR >= 0 && kingToR >= 0) {
            fromR = kingFromR; fromF = kingFromF; toR = kingToR; toF = kingToF;
        }
        if (fromR < 0 || toR < 0) return null;
        return "" + (char)('a' + fromF) + (8 - fromR) + "→"
                + (char)('a' + toF) + (8 - toR);
    }

    private char[][] forceValidGrid(char[][] grid) {
        FenBuilder.Validation v = FenBuilder.validate(
                classifier.bootstrapSide() == Side.BLACK ? FenBuilder.flip(grid) : grid);
        return v.ok ? grid : null;
    }

    private void queryEngineAndRender(BoardDetector.Board board, Bitmap currentBitmap) {
        if (confirmedGrid == null) return;
        FenBuilder.Validation v = FenBuilder.validate(
                classifier.bootstrapSide() == Side.BLACK
                        ? FenBuilder.flip(confirmedGrid) : confirmedGrid);
        if (!v.ok) {
            panelStatus("Invalid: " + v.reason);
            return;
        }
        String fen = FenBuilder.build(confirmedGrid, classifier.bootstrapSide(), userSide,
                castlingRightsFen(), enPassantTarget, halfmoveClock, fullmoveNumber);
        if (fen == null) { panelStatus("FEN build failed"); return; }
        if (fen.equals(lastEngineFen) && currentArrows != null && !currentArrows.isEmpty()) {
            repushCurrentArrows(board);
            return;
        }

        int think = Prefs.thinkMs(getApplicationContext());
        int multiPv = Math.max(1, Math.min(3, Prefs.multiPv(getApplicationContext())));
        panelStatus("Analysing position…");
        try {
            if (!engineReady) {
                panelStatus("Restarting chess engine…");
                scheduleEngineRestart();
                return;
            }
            long t0 = System.currentTimeMillis();
            List<StockfishEngine.Pv> pvs = engine.topMoves(fen, think, multiPv);
            long dt = System.currentTimeMillis() - t0;
            if (pvs.isEmpty()) {
                lastEngineFen = "";
                panelStatus("No move returned · retrying");
                return;
            }
            currentArrows = buildArrows(pvs, board);
            if (currentArrows.isEmpty()) {
                lastEngineFen = "";
                panelStatus("Move could not be mapped · retrying");
                return;
            }
            lastPvs = pvs;
            lastEngineFen = fen;
            lastEngineUci = pvs.get(0).uci;
            lastDisplayedArrowFen = fen;
            OverlayService.pushArrows(currentArrows, boardBoundsOnScreen(board));
            StockfishEngine.Pv best = pvs.get(0);
            String evalStr = best.mate
                    ? "M" + Math.abs(plyToMate(best.cp))
                    : String.format(java.util.Locale.US, "%+.2f", best.cp / 100.0);
            String opponentPrefix = lastOpponentMoveText.isEmpty() ? ""
                    : "BOT " + lastOpponentMoveText + "  ·  ";
            panelEval(opponentPrefix + "YOU " + formatUci(best.uci) + "  " + evalStr);
            panelStatus("Best move ready · " + dt + " ms");
            scheduleAutoPlay(fen, pvs.get(0).uci, board);
        } catch (Exception e) {
            lastEngineFen = "";
            currentArrows.clear();
            OverlayService.clearArrowsOnly();
            Log.w(TAG, "engine query failed", e);
            panelStatus("Engine error · recovering");
            scheduleEngineRestart();
        }
    }

    private void scheduleEngineRestart() {
        if (worker == null || engineRestartScheduled) return;
        engineRestartScheduled = true;
        worker.postDelayed(() -> {
            try {
                if (engine != null) engine.stop();
                engine = new StockfishEngine();
                engine.start(getApplicationContext());
                engineReady = true;
                lastEngineFen = "";
                panelStatus("Engine recovered · analysing");
            } catch (Exception e) {
                engineReady = false;
                Log.e(TAG, "engine recovery failed", e);
                panelStatus("Engine unavailable · tap recalibrate or restart");
            } finally {
                engineRestartScheduled = false;
            }
        }, 1500L);
    }

    private void repushCurrentArrows(BoardDetector.Board board) {
        if (lastPvs == null || lastPvs.isEmpty()) return;
        // Rebuild from the stored engine lines so the arrows follow the board
        // when the board moves on screen (rotation, panel, page scroll).
        currentArrows = buildArrows(lastPvs, board);
        if (currentArrows.isEmpty()) return;
        OverlayService.pushArrows(currentArrows, boardBoundsOnScreen(board));
    }

    // ---------- auto play ----------

    /**
     * Schedules a drag gesture for the best move when Auto Play is on.
     * Only runs on the user's turn, only after the engine answered for the
     * position that is still on screen, and retries a limited number of times.
     */
    private void scheduleAutoPlay(String fen, String uci, BoardDetector.Board board) {
        if (paused || board == null) return;
        if (fen == null || fen.isEmpty() || uci == null || uci.length() < 4) return;
        if (!Prefs.autoPlay(getApplicationContext())) return;
        if (worker == null) return;
        if (!fen.equals(autoPlayFen)) {
            autoPlayFen = fen;
            autoPlayAttempts = 0;
            autoPlayAt = 0L;
        }
        if (autoPlayAttempts >= MAX_AUTO_PLAY_ATTEMPTS) return;
        long now = System.currentTimeMillis();
        if (autoPlayAt != 0L && now - autoPlayAt < AUTO_PLAY_RETRY_MS) return;
        if (!AutoPlayAccessibilityService.isConnected()) {
            autoPlayAt = now;
            panelStatus("Auto play: enable Chess Vision in Accessibility");
            return;
        }
        autoPlayAt = now;
        autoPlayAttempts++;
        final String moveUci = uci;
        worker.postDelayed(() -> dispatchAutoPlay(fen, moveUci), 450L);
    }

    private void dispatchAutoPlay(String fen, String uci) {
        if (paused || confirmedGrid == null || observedStm != userSide) return;
        if (!Prefs.autoPlay(getApplicationContext())) return;
        if (!AutoPlayAccessibilityService.isConnected()) {
            panelStatus("Auto play: accessibility service is off");
            return;
        }
        if (!fen.equals(fenOf(confirmedGrid))) return;
        BoardDetector.Board board = lastKnownBoard;
        if (board == null) return;

        Side persp = classifier.bootstrapSide();
        BoardProjection proj = projectionFor(board);
        float[] from = squareCenterOnScreen(proj, uci.charAt(0) - 'a', uci.charAt(1) - '1', persp);
        float[] to   = squareCenterOnScreen(proj, uci.charAt(2) - 'a', uci.charAt(3) - '1', persp);
        boolean sent = AutoPlayAccessibilityService.playMove(from[0], from[1], to[0], to[1]);
        if (sent) {
            String promo = uci.length() > 4 ? " · pick the promotion piece" : "";
            panelStatus("Auto play " + formatUci(uci) + promo);
        } else {
            panelStatus("Auto play gesture rejected · retrying");
        }
    }

    /** Maps board-grid cells to screen pixels for one detected board. */
    private static final class BoardProjection {
        final float cellX, cellY, left, top;

        BoardProjection(BoardDetector.Board board, float capToScreenX, float capToScreenY) {
            this.cellX = board.square * capToScreenX;
            this.cellY = board.square * capToScreenY;
            this.left  = board.left * capToScreenX;
            this.top   = board.top  * capToScreenY;
        }

        float centerX(int col) { return left + (col + 0.5f) * cellX; }
        float centerY(int row) { return top  + (row + 0.5f) * cellY; }
    }

    private BoardProjection projectionFor(BoardDetector.Board board) {
        return new BoardProjection(board, capToScreenX, capToScreenY);
    }

    /** Screen-pixel centre of a square. file 0..7 = a..h, rank 0..7 = 1..8. */
    private float[] squareCenterOnScreen(BoardProjection proj, int file, int rank, Side persp) {
        int col = file, row = 7 - rank;                 // white pieces at the bottom
        if (persp == Side.BLACK) { col = 7 - file; row = rank; }
        return new float[] { proj.centerX(col), proj.centerY(row) };
    }

    private List<ArrowOverlayView.Arrow> buildArrows(
            List<StockfishEngine.Pv> pvs, BoardDetector.Board board) {
        List<ArrowOverlayView.Arrow> out = new ArrayList<>();
        Side persp = classifier.bootstrapSide();
        BoardProjection proj = projectionFor(board);
        float cellAvg = (proj.cellX + proj.cellY) * 0.5f;
        for (int i = 0; i < pvs.size(); i++) {
            String uci = pvs.get(i).uci;
            if (uci == null || uci.length() < 4) continue;
            int fromFile = uci.charAt(0) - 'a', fromRank = uci.charAt(1) - '1';
            int toFile = uci.charAt(2) - 'a', toRank = uci.charAt(3) - '1';
            float[] from = squareCenterOnScreen(proj, fromFile, fromRank, persp);
            float[] to   = squareCenterOnScreen(proj, toFile, toRank, persp);
            String lbl = (i == 0 ? "★ " : "") + uci;
            float width = Math.max(8f, ARROW_WIDTHS[i] * Math.min(1.5f, cellAvg / 60f));
            out.add(new ArrowOverlayView.Arrow(from[0], from[1], to[0], to[1],
                    ARROW_COLORS[i], width, lbl));
        }
        return out;
    }

    private char[][] repairWithMoveLogic(char[][] prev, char[][] curr) {
        if (prev == null || curr == null) return curr;
        char emptiedPiece = 0;
        int emptiedCount = 0, filledCount = 0;
        int[] filledPos = null;
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                char p = prev[r][f] == 0 ? '.' : prev[r][f];
                char c = curr[r][f] == 0 ? '.' : curr[r][f];
                if (p == c) continue;
                if (p != '.' && c == '.') {
                    if (emptiedCount == 0) emptiedPiece = p;
                    emptiedCount++;
                } else if (p == '.' && c != '.') {
                    filledCount++;
                    filledPos = new int[]{r, f};
                }
            }
        }
        if (emptiedCount == 1 && filledCount == 1 && filledPos != null) {
            char arrived = curr[filledPos[0]][filledPos[1]];
            if (Character.isUpperCase(arrived) == Character.isUpperCase(emptiedPiece)
                    && arrived != emptiedPiece) {
                boolean isPromotion = Character.toLowerCase(emptiedPiece) == 'p'
                        && (filledPos[0] == 0 || filledPos[0] == 7);
                if (!isPromotion) {
                    curr[filledPos[0]][filledPos[1]] = emptiedPiece;
                }
            }
        }
        return curr;
    }

    private String fenOf(char[][] grid) {
        if (grid == null) return "";
        String f = FenBuilder.build(grid, classifier.bootstrapSide(), userSide,
                castlingRightsFen(), enPassantTarget, halfmoveClock, fullmoveNumber);
        return f == null ? "" : f;
    }

    private boolean gridsEqual(char[][] a, char[][] b) {
        if (a == null || b == null) return false;
        for (int r = 0; r < 8; r++) if (!Arrays.equals(a[r], b[r])) return false;
        return true;
    }

    private char[][] startingGridFor(Side userSide) {
        char[][] base = {
            {'r','n','b','q','k','b','n','r'},
            {'p','p','p','p','p','p','p','p'},
            {'.','.','.','.','.','.','.','.'},
            {'.','.','.','.','.','.','.','.'},
            {'.','.','.','.','.','.','.','.'},
            {'.','.','.','.','.','.','.','.'},
            {'P','P','P','P','P','P','P','P'},
            {'R','N','B','Q','K','B','N','R'},
        };
        if (userSide == Side.BLACK) {
            char[][] o = new char[8][8];
            for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) o[r][f] = base[7-r][7-f];
            return o;
        }
        return base;
    }

    private int plyToMate(int cp) { return cp > 0 ? 100000 - cp : -(100000 + cp); }

    private String formatUci(String uci) {
        if (uci == null || uci.length() < 4) return uci == null ? "?" : uci;
        return uci.substring(0, 2) + "→" + uci.substring(2, 4)
                + (uci.length() > 4 ? "=" + Character.toUpperCase(uci.charAt(4)) : "");
    }

    private Rect boardBoundsOnScreen(BoardDetector.Board board) {
        BoardProjection proj = projectionFor(board);
        return new Rect(
                Math.round(proj.left),
                Math.round(proj.top),
                Math.round(proj.left + 8 * proj.cellX),
                Math.round(proj.top  + 8 * proj.cellY));
    }

    private void panelStatus(String s) {
        FloatingPanel p = OverlayService.panel();
        if (p != null) p.setStatus(s);
    }

    private void panelEval(String s) {
        FloatingPanel p = OverlayService.panel();
        if (p != null) p.setEval(s);
    }

    private void setupVirtualDisplay() {
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE))
                .getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        float maxEdge = Math.max(screenW, screenH);
        float scale = Math.min(1f, 800f / maxEdge);
        captureW = Math.round(screenW * scale);
        captureH = Math.round(screenH * scale);
        density  = dm.densityDpi;
        capToScreenX = (float) screenW / captureW;
        capToScreenY = (float) screenH / captureH;

        Log.i(TAG, "screen=" + screenW + "x" + screenH
                + " capture=" + captureW + "x" + captureH);

        reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 4);
        virtualDisplay = projection.createVirtualDisplay(
                "Chess VisionVD", captureW, captureH, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, worker);
    }

    private Bitmap imageToBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int w = image.getWidth();
        int h = image.getHeight();
        int rowPadding = rowStride - pixelStride * w;
        if (pixelStride != 4 || rowStride < pixelStride * w) {
            throw new IllegalStateException("Unsupported screen frame layout");
        }
        int bitmapW = (rowStride + pixelStride - 1) / pixelStride;
        if (bitmapW < w) throw new IllegalStateException("Invalid screen frame stride");

        Bitmap raw = Bitmap.createBitmap(bitmapW, h, Bitmap.Config.ARGB_8888);
        int outputRowBytes = bitmapW * pixelStride;
        int requiredInput = rowStride * (h - 1) + pixelStride * w;
        buf.rewind();
        if (buf.remaining() < requiredInput) {
            raw.recycle();
            throw new IllegalStateException("Incomplete screen frame buffer");
        }
        ByteBuffer packed = ByteBuffer.allocate(outputRowBytes * h);
        byte[] row = new byte[outputRowBytes];
        for (int y = 0; y < h; y++) {
            java.util.Arrays.fill(row, (byte) 0);
            int bytesToRead = y == h - 1 ? pixelStride * w : rowStride;
            buf.get(row, 0, bytesToRead);
            packed.put(row);
        }
        packed.flip();
        raw.copyPixelsFromBuffer(packed);
        if (bitmapW != w) {
            Bitmap cropped = Bitmap.createBitmap(raw, 0, 0, w, h);
            raw.recycle();
            return cropped;
        }
        return raw;
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, getString(R.string.notif_channel),
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent stopIntent = new Intent(this, ScreenCaptureService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(R.drawable.ic_chessvision)
                .setOngoing(true)
                .addAction(0, "Stop", stopPi)
                .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(7, n);
        }
        startService(new Intent(this, com.chessvision.overlay.OverlayService.class));
    }

    @Override public void onDestroy() {
        if (worker != null) worker.removeCallbacksAndMessages(null);
        try { if (engine != null) engine.stop(); } catch (Exception ignored) {}
        if (virtualDisplay != null) virtualDisplay.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (workerThread != null) workerThread.quitSafely();
        stopService(new Intent(this, com.chessvision.overlay.OverlayService.class));
        super.onDestroy();
    }
}
