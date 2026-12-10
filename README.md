# Chess Vision Android

A polished Android companion for analysing chess positions against bots.

## Features in this build
- Interactive chessboard with legal move highlighting
- Move history, undo, new game and board flip
- FEN import and copy
- Bundled Stockfish 19 lite single-threaded WebAssembly engine
- Local analysis with three principal variations and evaluation display
- Dark mobile-first interface

## Important limitation
This version does **not** automatically detect the Chess.com board, read another app's screen, or draw a floating overlay over Chess.com. To analyse a bot game, mirror the moves on this board or paste a FEN position, then tap **Analyse Position**.

## Build
GitHub Actions downloads the open-source chess rules library and Stockfish 19 lite engine, builds the debug APK, and uploads `chess-vision-debug-apk` as an artifact.

Stockfish.js is distributed under GPL-3.0. Its license is included in the APK assets. See https://github.com/nmrugg/stockfish.js.
