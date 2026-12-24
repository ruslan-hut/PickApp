# UI review, December 2026

Consistency pass over every screen and dialog. One stage — one commit.

## Stage 1. Texts the worker sees

- [x] 1. QR login shows the raw error key (`ScanLoginScreen`)
- [x] 2. Printer picker and login show the exception text, server address included
- [x] 3. `values-ru` lacks 19 strings, the "document no longer yours" dialog among them
- [x] 4. "Clear cache" does the same as "Force sync" — remove it

## Stage 2. Dialogs

- [x] 5. Two looks: `ConfirmDialog` and twelve bare `AlertDialog`s on the stock Material lavender; `surfaceContainer*` roles are not in the theme
- [x] 6. Two different quantity dialogs
- [x] 7. Button labels: action verb / Yes–No / OK–No
- [x] 8. "Leave the document?": three equal buttons, "Release" does not stand out

## Stage 3. Presenting data

- [x] 9. A failed scan is a red dialog in one case and a snackbar in another
- [x] 10. Snackbar and system Toast on the same screen
- [x] 11. No "Offline" banner on the document list and the classic document
- [x] 12. Weight in g and in kg; two date formats

## Stage 4. Look

- [x] 13. Pill and 12 dp buttons side by side
- [x] 14. Low contrast: parked text in the dark theme, "By cells" and "Review" badges, "Sent" badge, totals on coloured cards
- [x] 15. Debug journal in English with its own app bar; unused common components
