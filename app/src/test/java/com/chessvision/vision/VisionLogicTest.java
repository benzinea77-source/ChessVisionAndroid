package com.chessvision.vision;

import com.chessvision.util.Side;
import org.junit.Test;
import static org.junit.Assert.*;

public class VisionLogicTest {
    private char[][] start() {
        return new char[][] {
            {'r','n','b','q','k','b','n','r'},
            {'p','p','p','p','p','p','p','p'},
            {'.','.','.','.','.','.','.','.'},
            {'.','.','.','.','.','.','.','.'},
            {'.','.','.','.','.','.','.','.'},
            {'.','.','.','.','.','.','.','.'},
            {'P','P','P','P','P','P','P','P'},
            {'R','N','B','Q','K','B','N','R'}
        };
    }

    @Test public void startingPositionPassesValidation() {
        assertTrue(FenBuilder.validate(start()).ok);
    }

    @Test public void startingPositionBuildsExpectedFen() {
        assertEquals("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w - - 0 1",
                FenBuilder.build(start(), Side.WHITE, Side.WHITE));
    }

    @Test public void fenPreservesCastlingEnPassantAndMoveCounters() {
        assertEquals("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq e3 7 12",
                FenBuilder.build(start(), Side.WHITE, Side.WHITE, "KQkq", "e3", 7, 12));
    }

    @Test public void pawnAdvanceIsRecognizedAsWhiteQuietMove() {
        char[][] before = start();
        char[][] after = start();
        after[6][4] = '.';
        after[4][4] = 'P';
        MoveAnalyzer.Result result = MoveAnalyzer.analyze(before, after);
        assertEquals(MoveAnalyzer.Kind.QUIET, result.kind);
        assertEquals(Side.WHITE, result.mover);
    }

    @Test public void captureIsRecognized() {
        char[][] before = start();
        before[4][4] = 'P';
        before[3][3] = 'p';
        char[][] after = start();
        after[4][4] = '.';
        after[3][3] = 'P';
        MoveAnalyzer.Result result = MoveAnalyzer.analyze(before, after);
        assertEquals(MoveAnalyzer.Kind.CAPTURE, result.kind);
        assertEquals(Side.WHITE, result.mover);
    }

    @Test public void adjacentKingsAreRejected() {
        char[][] position = start();
        position[0][4] = '.';
        position[6][4] = 'k';
        assertFalse(FenBuilder.validate(position).ok);
    }
}