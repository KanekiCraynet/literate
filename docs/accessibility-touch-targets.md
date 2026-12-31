# Touch targets and the QA checker

Interactive controls target at least 48dp. Genre/status/type chips, poster
and grid cards, and settings rows/switches enforce this with
`heightIn(min = 48.dp)` or `minimumInteractiveComponentSize()`.

## Checker false positives (tinydroid `tools/qa`)

The checker's `small_touch_target` warning compares hierarchy bounds in
pixels against `min_px = 96`, which assumes density 2.0 (48dp x 2). Two
effects produce warnings for controls that already meet 48dp:

1. **Clipped bounds.** Hierarchy bounds are the visible part of a node.
   A chip, card, or switch partly below the fold or under an overlay
   reports only its visible height. Example from the 31 Dec 2026 run:
   "Genre Mystery" reported 69px tall while clipped, but its full bounds
   in an unclipped frame were 96px (886-982), exactly 48dp at density 2.0.
   Novel cards reported 66px and settings switches 9-51px for the same
   reason; fully visible they exceed 96px.
2. **Density assumption.** On a surface whose density is not 2.0, 96px is
   not 48dp, so pixel comparison alone cannot prove a violation.

To validate a warning, scroll the control fully into view and re-check its
bounds, or read the modifier in code. Only warnings that persist fully
visible are real defects.
