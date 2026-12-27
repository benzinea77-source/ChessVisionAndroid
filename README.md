# Nvrl assistant

A native Android screen-analysis companion for chess games against bots. It uses Android MediaProjection, a floating overlay, on-device board detection, starting-position calibration, and Stockfish 18.

## Implemented
- Android screen capture through a foreground MediaProjection service.
- Floating panel with pause, stop, side selection, and recalibration.
- Board detection from the captured screen.
- Starting-position calibration using the visible board theme and piece patterns.
- Position tracking and Stockfish 18 best-move search.
- Best-move arrows and a text readout for the side to move, on your turn and on the opponent's turn. The first arrow is the engine's best move.
- Arrow positions are rebuilt from the last engine lines, so they follow the board when the board moves on screen.
- Adjustable engine think time and number of displayed lines.
- ARM64 debug APK build.

## Accuracy limits
The detector and piece classifier are heuristic, not a trained neural network. The adapted MIT-licensed implementation documents occasional piece-type confusion in midgame positions, especially when same-colour pieces have similar visual features. A misread piece can produce a wrong recommendation. Treat arrows as hints, verify the board, and recalibrate if you change board theme, orientation, or colour.

The app expects the board to be at the normal starting position when first calibrated. It does not claim perfect recognition of arbitrary midgame positions.

## First use
1. Install the ARM64 APK on a modern Android phone.
2. Open Nvrl assistant and choose White or Black.
3. Enable the floating overlay permission.
4. Open your bot game at its initial position.
5. Tap Start Screen Analysis and approve Android's screen-capture prompt.
6. Keep the full board visible. Wait for the floating panel to report calibration.
7. The app then shows the best move: a red arrow on the board and the move text (for example `YOUR BEST  e2→e4  +0.35`) in the panel. Pause or stop using the panel.
8. Play your move in the game. The app detects it and shows the next best move.

If calibration fails, make sure the entire board is visible and not covered by a dialog. Confirm the selected colour matches the side shown at the bottom of the board.

## Build and verification
GitHub Actions downloads official Stockfish 18 Android binaries, verifies their SHA-256 checksums, runs JVM unit tests, builds the ARM64 debug APK, and uploads it as an artifact. The ARM64 artifact is intended for most current Android phones.

## Credits and licenses
The screen capture, board detector, piece classifier, overlay, and Stockfish bridge are adapted from [OpenCheps](https://github.com/Sethdsai/opencheps), used under its MIT license. Copyright remains with the original contributors; see [LICENSE](LICENSE).

Stockfish is distributed under GPL-3.0. Its official Android binary is fetched during CI from [official Stockfish releases](https://github.com/official-stockfish/Stockfish/releases).
