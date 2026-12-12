# Editor and Files review

The proposed [UI branch](https://github.com/lexawhatt/DroidXScript/tree/a8d2085) starts at upstream `0510434`. These captures show the UI changes in isolation. Both versions used the same Xiaomi 2201116TG running Android 13 at 1080 × 2400. The candidate debug APK used a separate application ID and label to protect the existing installation.

## Using the keyboard

| Before | After |
| --- | --- |
| [![Original editor with the file strip and console preview](../evidence/01-editor-before.png)](../evidence/01-editor-before.png) | [![Editor with the keyboard open](editor-now.png)](editor-now.png) |

The same file is open at line 4, column 6. The file strip and preview return when the keyboard closes.

## Line 7, column 6

| 336 × 361 dp with default font size | 296 × 235 dp with 130% font size |
| --- | --- |
| [![Line 7 at default font size](editor-336.png)](editor-336.png) | [![Line 7 at 130% font size](editor-296.png)](editor-296.png) |

These are Compose panels on the same phone. The test selects a character on line 7 and checks the cursor rectangle against the visible viewport after resizing. It also checks that the position and action menu remain accessible. The panel sizes exclude the app header, tabs, system insets and keyboard.

## Project files

| Before | After |
| --- | --- |
| [![Original file list](../evidence/10-files-before.png)](../evidence/10-files-before.png) | [![File list with search and sorting](files-now.png)](files-now.png) |

| Source root | Inside the folder |
| --- | --- |
| [![Source root with a folder](../files-root.png)](../files-root.png) | [![Nested file and parent navigation](../files-folder.png)](../files-folder.png) |

The last two panels use a fixture with `main.js` and `meh/test.js`. Their PNG files matched the previous folder captures byte for byte.

## Verification

The standard debug build produced app and test APKs. All 111 JVM tests passed. The isolated installation passed seven tests across `EditorKeyboardTest`, `EditorRegressionTest`, `EditorViewportTest`, `FileBrowserLayoutTest` and `WorkspaceSaveTest`. A separate capture run recorded the full screens. These checks cover one Android 13 device and do not establish compatibility with every keyboard or display.
