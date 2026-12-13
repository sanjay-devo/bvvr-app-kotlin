# BVVR design system (from user, 2026-12-13): ChatGPT-style monochrome
Colors light: primary #0d0d0d, on-primary #ffffff, canvas #fcfcfc, surface #ffffff, secondary #f3f3f3, ink #0d0d0d, ink-secondary #5d5d5d, border #e8e8e8. Semantic: info #0285ff, success #00a240, danger #e02e2a, warning #e25507 (status only).
Dark: canvas #000000, surface #212121, primary/ink #ffffff, ink-secondary #cdcdcd, control/secondary #414141.
Typography (system sans): display 32/40 w500 ls -0.8; headline 24/32 w400; title 20/28 w600; body 16/24; body-small 14/20; button 14/20 w600; caption 12/16. Support font scaling, no fixed-height text containers.
Radii: 4,6,8,10,12,16,20,24, full pill. Spacing 8dp grid: 4,8,12,16,20,24,32,40,48. Screen padding 16dp.
Controls: touch target >=48dp, button height 44-48dp, input 48dp radius 12 border 1dp, icon button 48dp, bottom nav 64dp, toolbar 56dp (canvas bg).
Components: primary button pill dark bg/white text, padding 0 20dp; secondary pill surface + 1dp border; soft pill #f3f3f3 h44; card surface radius 16 pad 16 1dp border; chip #f3f3f3 pill h36 pad 0 12; dialog/bottom-sheet radius 16 pad 24/20; snackbar dark-surface radius 10.
Android: native nav, top app bar with back, bottom nav, edge-to-edge with insets, ripple, Material Symbols icons 20-24dp, 150-250ms animations, portrait+landscape, accessibility labels, no color-only status.
Don'ts: no brand colors, no heavy shadows, no mixed fonts, no web-style nav, no inconsistent radii, no tiny targets, no clutter.
Camera screen reference: standard default Android phone camera app layout (full-bleed preview; bottom bar with gallery thumbnail left, big round record button centre, flip camera right; quality selector at top; timer while recording) — Video mode only.
