# DroidXScript screenshot evidence

Captured on 12 December 2026 with a Xiaomi 2201116TG running Android 13. Open any image for the full resolution. The 21 phone screenshots are 1080 × 2400. The three terminal screenshots are 1320 × 768.

[Editor](#editor-space) · [Diagnostics](#from-error-to-location) · [Files](#files-layout) · [ADB](#terminal-controls) · [Stop regression](#stop-on-the-phone)

## Editor space

| 01 · Earlier editor | 02 · Current editor | 03 · Line 7, column 6 |
| --- | --- | --- |
| [![Earlier editor](01-editor-before.png)](01-editor-before.png) | [![Current editor](02-editor-now.png)](02-editor-now.png) | [![Line 7, column 6](03-line-seven.png)](03-line-seven.png) |
| The tab strip and console preview leave about 390 pixels for code. | The same file and keyboard leave about 690 pixels for code. | The caret stays visible with the keyboard open and a longer file. |

## JavaScript assistance

| 04 · Completion | 05 · Inserted call | 06 · Parameter hint |
| --- | --- | --- |
| [![Completion](04-completion.png)](04-completion.png) | [![Inserted call](05-completed.png)](05-completed.png) | [![Parameter hint](06-signature.png)](06-signature.png) |
| The editor offers getBattery() in the existing row of accessory keys. | The completed call ends with a single pair of parentheses. | The caret is inside sleep() and the hint names the argument in milliseconds. |

## From error to location

| 07 · Inline warning | 08 · Diagnostic | 09 · Jump to issue |
| --- | --- | --- |
| [![Inline warning](07-warning.png)](07-warning.png) | [![Diagnostic](08-diagnostics.png)](08-diagnostics.png) | [![Jump to issue](09-jump.png)](09-jump.png) |
| A deliberate spelling error highlights line 7 and the issue counter shows one finding. | The checker identifies the unknown getBatery() call at line 7, column 23. | Selecting the message moves the caret to the start of the misspelled method. |

## Files layout

| 10 · Earlier file list | 11 · Current file list |
| --- | --- |
| [![Earlier file list](10-files-before.png)](10-files-before.png) | [![Current file list](11-files-now.png)](11-files-now.png) |
| The one-file project shows five actions above the search box. | The same project has search and creation on one row, with extra actions in the menu. |

## Project navigation

| 12 · Project root | 13 · Inside telemetry | 14 · Recursive search |
| --- | --- | --- |
| [![Project root](12-files-root.png)](12-files-root.png) | [![Inside telemetry](13-files-folder.png)](13-files-folder.png) | [![Recursive search](14-files-search.png)](14-files-search.png) |
| Power Monitor has two source folders, one entry point and a data file. | The path and both JavaScript modules are visible in the folder. | Searching from the root finds battery.js and shows its parent folder. |

## Terminal controls

| 15 · Source file | 16 · Link approval |
| --- | --- |
| [![Source file](15-script.png)](15-script.png) | [![Link approval](16-confirm-link.png)](16-confirm-link.png) |
| The fixture reads one battery sample and waits up to 30 seconds for a stop request. | The approval prompt names the project and explains when access ends. |

| 17 · Run approval | 18 · Stop approval |
| --- | --- |
| [![Run approval](17-confirm-run.png)](17-confirm-run.png) | [![Stop approval](18-confirm-stop.png)](18-confirm-stop.png) |
| The confirmation identifies the source file and project. | The stop request is confirmed separately while the script runs. |

## One live run

| 19 · Phone console | 20 · Terminal console |
| --- | --- |
| [![Phone console](19-console.png)](19-console.png) | [![Terminal console](20-tui-live.png)](20-tui-live.png) |
| The review app shows the battery snapshot and the active execution. | The Rust client receives the same messages from the same run over ADB. |

## Stop on the phone

| 21 · Earlier result | 22 · Current result |
| --- | --- |
| [![Earlier result](21-console-stop-before.png)](21-console-stop-before.png) | [![Current result](22-console-stop.png)](22-console-stop.png) |
| The previous run reports IsolateTerminated after the replacement session is ready. | The session is ready for the next run without a stale error. |

## Stop in the terminal

| 23 · Earlier terminal | 24 · Current terminal |
| --- | --- |
| [![Earlier terminal](23-tui-stopped-before.png)](23-tui-stopped-before.png) | [![Current terminal](24-tui-stopped.png)](24-tui-stopped.png) |
| The late failure reached the terminal as well as the Android console. | The final messages confirm the stop and the recovered session. |

## Capture notes

The earlier editor and file manager images come from the same phone with the same one-file project. The current editor shows more code while the software keyboard is open. Window size, keyboard and font scale affect the result on other phones.

The remaining examples use a temporary Power Monitor project in DroidXScript Review. Android instrumentation operated the UI and accepted the prompts for the test script. The Rust client ran in Kitty over an authorized USB connection. A display filter replaced the serial number with PHONE-01 before capture. The phone and terminal show the same live sample of 75%, 4456 mV and 28 °C.

The stop comparison uses two runs. The earlier capture used 37a6814 and the current capture used ff60e0a. Each read the battery once and then waited for a stop request. The battery readings and the last demo message differ between runs. The regression test failed on the earlier version and passed on the current one. It also confirmed that a real JavaScript exception from the next run still appears.
