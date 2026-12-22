package com.thinkcanvas.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticNavigationTest {
    @Test fun tierUsesVisibleBodySizeAndBoundaryValues() {
        assertEquals(SemanticTier.NEAR, semanticTier(14f, 9f / 14f))
        assertEquals(SemanticTier.MID, semanticTier(14f, 5f / 14f))
        assertEquals(SemanticTier.FAR, semanticTier(14f, .25f))
        assertEquals(SemanticTier.NEAR, semanticTier(18f, .5f))
        assertEquals(SemanticTier.MID, semanticTier(10f, .5f))
    }

    @Test fun collapsedRegionHidesContentButPreservesSelectedAndSnapshot() {
        val outer = ShapeElement(id = "outer", kind = ShapeKind.REGION,
            x = 0f, y = 0f, width = 110f, height = 100f, name = "まとまり")
        val inner = ShapeElement(id = "inner", kind = ShapeKind.REGION,
            x = 10f, y = 10f, width = 40f, height = 40f, name = "内側")
        val inside = TextElement(id = "inside", text = "探す内容", x = 20f, y = 20f)
        val outside = TextElement(id = "outside", text = "外", x = 200f, y = 20f)
        val snapshot = BoardSnapshot(texts = listOf(inside, outside), shapes = listOf(outer, inner))
        val projection = snapshot.semanticProjection(1f, 14f)
        assertEquals(setOf("inner", "inside"), projection.hidden)
        assertFalse(projection.visible("inside"))
        assertTrue(projection.visible("outside"))
        assertTrue(projection.farLikeRegion("outer"))
        assertTrue(snapshot.semanticProjection(1f, 14f, setOf("inside")).visible("inside"))
        assertEquals(listOf(inside, outside), snapshot.texts)
    }

    @Test fun semanticProjectionUsesResolvedTextBoundsWithoutEstimatingMissingGeometry() {
        val title = TextElement(id = "long-title", text = "A".repeat(30),
            kind = TextKind.BODY, x = 0f, y = 0f)
        val region = ShapeElement(id = "region", kind = ShapeKind.REGION,
            x = 100f, y = 0f, width = 400f, height = 300f, name = "Group")
        val snapshot = BoardSnapshot(texts = listOf(title), shapes = listOf(region))
        assertTrue(snapshot.semanticProjection(.5f, 14f, pixelsPerDp = 3f)
            .visible("long-title"))
        assertFalse(snapshot.semanticProjection(.5f, 14f, pixelsPerDp = 3f,
            resolvedRenderedBounds = mapOf("long-title" to WorldBounds(0f, 0f, 300f, 60f)))
            .visible("long-title"))
    }

    @Test fun farViewHidesBodyAndSmallInkButKeepsSearchHit() {
        val body = TextElement(id = "body", text = "探す", x = 10f, y = 10f)
        val title = TextElement(id = "title", text = "見出し", kind = TextKind.TITLE, x = 200f, y = 10f)
        val stroke = InkStroke(id = "stroke", startedAt = 0, endedAt = 1,
            inputType = InkInputType.TOUCH,
            points = listOf(InkPoint(0f, 0f, 0), InkPoint(10f, 0f, 1)))
        val ink = InkElement(id = "ink", kind = InkKind.PEN, strokes = listOf(stroke))
        val snapshot = BoardSnapshot(texts = listOf(body, title), ink = listOf(ink))
        val projection = snapshot.semanticProjection(.25f, 14f)
        assertEquals(SemanticTier.FAR, projection.tier)
        assertFalse(projection.visible("body"))
        assertFalse(projection.visible("ink"))
        assertTrue(projection.visible("title"))
        assertTrue(snapshot.semanticProjection(.25f, 14f, setOf("body")).visible("body"))
    }

    @Test fun farInkVisibilityIncludesRenderedBrushWidth() {
        val stroke = InkStroke(id = "line", startedAt = 0, endedAt = 1,
            inputType = InkInputType.TOUCH,
            points = listOf(InkPoint(0f, 0f, 0), InkPoint(60f, 0f, 1)))
        val marker = InkElement(id = "marker", kind = InkKind.MARKER, strokes = listOf(stroke))
        val pen = InkElement(id = "pen", kind = InkKind.PEN, strokes = listOf(stroke))
        val projection = BoardSnapshot(ink = listOf(marker, pen)).semanticProjection(.25f, 14f)
        assertTrue(projection.visible("marker"))
        assertFalse(projection.visible("pen"))
    }

    @Test fun regionCollapseUsesStrictWidthAndHeightBoundaries() {
        fun collapsed(width: Float, height: Float): Boolean {
            val region = ShapeElement(id = "region", kind = ShapeKind.REGION,
                x = 0f, y = 0f, width = width, height = height, name = "Group")
            return "region" in BoardSnapshot(shapes = listOf(region))
                .semanticProjection(1f, 14f).collapsedRegions
        }
        assertFalse(collapsed(120f, 90f))
        assertTrue(collapsed(119.9f, 90f))
        assertTrue(collapsed(120f, 89.9f))
        val denseRegion = ShapeElement(id = "dense", kind = ShapeKind.REGION,
            x = 0f, y = 0f, width = 300f, height = 300f, name = "Group")
        val denseSnapshot = BoardSnapshot(shapes = listOf(denseRegion))
        assertFalse("dense" in denseSnapshot.semanticProjection(.5f, 14f).collapsedRegions)
        assertTrue("dense" in denseSnapshot.semanticProjection(.5f, 14f,
            pixelsPerDp = 3f).collapsedRegions)
    }

    @Test fun clippedTitleIsNotRenderedOrHitUnlessSelected() {
        val title = TextElement(id = "title", text = "長い見出し", kind = TextKind.TITLE,
            x = 93f, y = 20f)
        val neighbor = ShapeElement(id = "neighbor", kind = ShapeKind.RECTANGLE,
            x = 100f, y = 0f, width = 50f, height = 100f)
        val snapshot = BoardSnapshot(texts = listOf(title), shapes = listOf(neighbor))
        assertFalse(snapshot.semanticProjection(.5f, 14f).visible("title"))
        assertTrue(snapshot.semanticProjection(.5f, 14f, setOf("title")).visible("title"))
        val partlyClipped = title.copy(x = 50f)
        val midSnapshot = BoardSnapshot(texts = listOf(partlyClipped), shapes = listOf(neighbor))
        assertTrue(midSnapshot.semanticProjection(.5f, 14f).visible("title"))
        assertFalse(midSnapshot.semanticProjection(.5f, 14f,
            pixelsPerDp = 3f, titleDp = 15f).visible("title"))
        val wrapped = title.copy(text = "長い見出し".repeat(12), x = 70f, y = 0f)
        val firstLineNeighbor = neighbor.copy(y = 0f, height = 25f)
        assertFalse(BoardSnapshot(texts = listOf(wrapped), shapes = listOf(firstLineNeighbor))
            .semanticProjection(.5f, 14f).visible("title"))
        val enclosing = ShapeElement(id = "enclosing", kind = ShapeKind.REGION,
            x = 0f, y = 0f, width = 100f, height = 100f)
        val edgeTitle = wrapped.copy(x = 90f)
        assertFalse(BoardSnapshot(texts = listOf(edgeTitle), shapes = listOf(enclosing))
            .semanticProjection(.5f, 14f).visible("title"))
        val overlapping = neighbor.copy(x = 50f, width = 80f)
        assertFalse(BoardSnapshot(texts = listOf(edgeTitle), shapes = listOf(overlapping))
            .semanticProjection(.5f, 14f).visible("title"))
    }

    @Test fun smallOutlineShapeDoesNotClipFarTitle() {
        val title = TextElement(id = "title", text = "見出し", kind = TextKind.TITLE,
            x = 0f, y = 0f)
        val small = ShapeElement(id = "small", kind = ShapeKind.RECTANGLE,
            x = 10f, y = 0f, width = 40f, height = 30f)
        val snapshot = BoardSnapshot(texts = listOf(title), shapes = listOf(small))
        val projection = snapshot.semanticProjection(.25f, 14f)
        assertTrue(projection.visible("small"))
        assertTrue("small" in projection.outlineShapes)
        assertTrue(projection.visible("title"))
        assertFalse(projection.titleBoundary("small"))
        assertEquals(null, snapshot.titleAvailableWidth(title, 22.5f,
            snapshot.shapes.filter { projection.titleBoundary(it.id) }))
        val selected = snapshot.semanticProjection(.25f, 14f, setOf("small"))
        assertTrue(selected.visible("small"))
        assertTrue("small" !in selected.outlineShapes)
        assertTrue(selected.titleBoundary("small"))
        assertFalse(selected.visible("title"))
    }

    @Test fun outlineThresholdAppliesToFarRectanglesAndEllipsesOnly() {
        val rectangle = ShapeElement(id = "rect", kind = ShapeKind.RECTANGLE,
            x = 0f, y = 0f, width = 100f, height = 80f)
        val ellipse = rectangle.copy(id = "ellipse", kind = ShapeKind.ELLIPSE, x = 120f)
        val exact = rectangle.copy(id = "exact", x = 240f, width = 96f, height = 96f)
        val ordinary = rectangle.copy(id = "ordinary", x = 360f, width = 100f, height = 100f)
        val region = rectangle.copy(id = "region", kind = ShapeKind.REGION, x = 480f,
            width = 100f, height = 100f)
        val minimum = rectangle.copy(id = "minimum", x = 600f, width = 40f, height = 30f)
        val snapshot = BoardSnapshot(shapes = listOf(rectangle, ellipse, exact, ordinary, region, minimum))
        val far = snapshot.semanticProjection(.25f, 14f)
        assertEquals(setOf("rect", "ellipse", "minimum"), far.outlineShapes)
        assertTrue(far.visible("exact"))
        assertTrue(far.visible("ordinary"))
        assertTrue("region" !in far.outlineShapes)
        val denseFar = snapshot.semanticProjection(.25f, 14f, pixelsPerDp = 3f)
        assertTrue(denseFar.visible("rect"))
        assertTrue("rect" in denseFar.outlineShapes)
        assertTrue("ellipse" in denseFar.outlineShapes)
        val minimumScale = snapshot.semanticProjection(.15f, 14f, pixelsPerDp = 4f)
        assertTrue(minimumScale.visible("minimum"))
        assertTrue("minimum" in minimumScale.outlineShapes)
        val kept = snapshot.semanticProjection(.15f, 14f, setOf("minimum"), pixelsPerDp = 4f)
        assertTrue(kept.visible("minimum"))
        assertFalse("minimum" in kept.outlineShapes)
        assertTrue(snapshot.semanticProjection(.5f, 14f).outlineShapes.isEmpty())
        assertTrue(snapshot.semanticProjection(1f, 14f).outlineShapes.isEmpty())
    }

    @Test fun outlineProjectionPreservesCollapsedCoverageAndFullyHiddenShape() {
        val region = ShapeElement(id = "region", kind = ShapeKind.REGION,
            x = 0f, y = 0f, width = 300f, height = 300f, name = "Group")
        val covered = ShapeElement(id = "covered", kind = ShapeKind.RECTANGLE,
            x = 10f, y = 10f, width = 50f, height = 50f)
        val coveredText = TextElement(id = "covered-text", text = "inside", x = 20f, y = 20f)
        val containsHiddenBody = ShapeElement(id = "body-container", kind = ShapeKind.RECTANGLE,
            x = 400f, y = 0f, width = 80f, height = 80f)
        val body = TextElement(id = "body", text = "body", x = 420f, y = 20f)
        val snapshot = BoardSnapshot(texts = listOf(coveredText, body),
            shapes = listOf(region, covered, containsHiddenBody))
        val projection = snapshot.semanticProjection(.25f, 14f)
        assertFalse(projection.visible("covered"))
        assertFalse(projection.visible("covered-text"))
        assertFalse(projection.visible("body-container"))
        assertFalse(projection.visible("body"))
        assertTrue("region" !in projection.outlineShapes)
        assertTrue("covered" !in projection.outlineShapes)
        val kept = snapshot.semanticProjection(.25f, 14f, setOf("covered", "body"))
        assertTrue(kept.visible("covered"))
        assertFalse("covered" in kept.outlineShapes)
        assertTrue(kept.visible("body"))
        assertTrue(kept.visible("body-container"))
        assertTrue("body-container" in kept.outlineShapes)
    }

    @Test fun arrowToSmallOutlineStillUsesOtherFarVisibilityRules() {
        val small = ShapeElement(id = "small", kind = ShapeKind.RECTANGLE,
            x = 0f, y = 0f, width = 40f, height = 30f)
        val longArrow = ArrowElement(id = "long", from = ArrowEnd.Attached("small", .5f, .5f),
            to = ArrowEnd.Free(240f, 15f))
        val shortArrow = longArrow.copy(id = "short", to = ArrowEnd.Free(100f, 15f))
        val snapshot = BoardSnapshot(shapes = listOf(small), arrows = listOf(longArrow, shortArrow))
        val projection = snapshot.semanticProjection(.25f, 14f)
        assertTrue(projection.visible("small"))
        assertTrue(projection.visible("long"))
        assertFalse(projection.visible("short"))
    }

    @Test fun bentArrowUsesRenderedCurveExtentInFarView() {
        val curved = ArrowElement(id = "curved", from = ArrowEnd.Free(0f, 0f),
            to = ArrowEnd.Free(10f, 0f), bend = 200f)
        val straight = curved.copy(id = "straight", bend = 0f)
        val coincident = curved.copy(id = "coincident", to = ArrowEnd.Free(0f, 0f))
        val snapshot = BoardSnapshot(arrows = listOf(curved, straight, coincident))
        val far = snapshot.semanticProjection(.25f, 14f)
        assertTrue(far.visible("curved"))
        assertFalse(far.visible("straight"))
        assertFalse(far.visible("coincident"))
        assertFalse(snapshot.semanticProjection(.25f, 14f, pixelsPerDp = 3f)
            .visible("curved"))
    }

    @Test fun attachedArrowUsesSameEndpointOffsetAsRenderer() {
        val left = ShapeElement(id = "left", kind = ShapeKind.RECTANGLE,
            x = 0f, y = 0f, width = 100f, height = 100f)
        val right = left.copy(id = "right", x = 200f)
        val arrow = ArrowElement(id = "attached", from = ArrowEnd.Attached("left", 1f, .5f),
            to = ArrowEnd.Attached("right", 0f, .5f))
        val snapshot = BoardSnapshot(shapes = listOf(left, right), arrows = listOf(arrow))
        assertFalse(snapshot.semanticProjection(.25f, 14f).visible("attached"))
    }

    @Test fun collapsedRegionChecksRenderedArrowCenter() {
        val source = ShapeElement(id = "source", kind = ShapeKind.RECTANGLE,
            x = 0f, y = 0f, width = 100f, height = 100f)
        val region = ShapeElement(id = "region", kind = ShapeKind.REGION,
            x = 183f, y = 0f, width = 167f, height = 200f, name = "まとまり")
        val arrow = ArrowElement(id = "arrow", from = ArrowEnd.Attached("source", 1f, .5f),
            to = ArrowEnd.Free(250f, 50f))
        val snapshot = BoardSnapshot(shapes = listOf(source, region), arrows = listOf(arrow))
        assertFalse(snapshot.semanticProjection(.25f, 14f).visible("arrow"))
    }

    @Test fun lassoCannotSelectElementsHiddenByFarView() {
        val body = TextElement(id = "hidden", text = "本文", x = 10f, y = 10f)
        val title = TextElement(id = "visible", text = "見出し", kind = TextKind.TITLE,
            x = 100f, y = 10f)
        val snapshot = BoardSnapshot(texts = listOf(body, title))
        val bounds = listOf(WorldPoint(0f, 0f), WorldPoint(200f, 0f),
            WorldPoint(200f, 100f), WorldPoint(0f, 100f))
        assertEquals(setOf("hidden", "visible"), snapshot.lassoSelection(bounds))
        assertEquals(setOf("visible"), snapshot.visibleLassoSelection(bounds,
            snapshot.semanticProjection(.25f, 14f)))
    }

    @Test fun searchSortsBySavedPositionAndWrapsWithoutMutation() {
        val snapshot = BoardSnapshot(
            texts = listOf(
                TextElement(id = "b", text = "Idea two", x = 100f, y = 20f),
                TextElement(id = "a", text = "IDEA one", x = 10f, y = 20f)),
            shapes = listOf(ShapeElement(id = "c", kind = ShapeKind.REGION,
                x = 0f, y = 100f, width = 200f, height = 150f, name = "idea region")))
        assertEquals(listOf("a", "b", "c"), snapshot.searchCanvas("idea").map { it.id })
        assertEquals(2, searchIndex(0, -1, 3))
        assertEquals(0, searchIndex(2, 1, 3))
        assertTrue(snapshot.searchCanvas("missing").isEmpty())
        assertEquals("IDEA one", snapshot.texts.last().text)
        val tied = BoardSnapshot(texts = listOf(
            TextElement(id = "z", text = "same", x = 10f, y = 20f),
            TextElement(id = "a", text = "same", x = 10f, y = 20f)))
        assertEquals(listOf("a", "z"), tied.searchCanvas("same").map { it.id })
    }

    @Test fun zoomTargetsKeepWorldPointAndClampScale() {
        val viewport = Viewport(scale = 1f, panX = 30f, panY = -10f)
        val mid = viewport.cycleZoom(14f, 400f, 800f)
        assertEquals(.5f, mid.scale, .0001f)
        val (beforeX, beforeY) = viewport.screenToWorld(200f, 400f)
        val (afterX, afterY) = mid.screenToWorld(200f, 400f)
        assertEquals(beforeX, afterX, .0001f)
        assertEquals(beforeY, afterY, .0001f)
        assertEquals(.25f, mid.cycleZoom(14f, 400f, 800f).scale, .0001f)
        assertEquals(1f, mid.cycleZoom(14f, 400f, 800f)
            .cycleZoom(14f, 400f, 800f).scale, .0001f)
        val fromDoubleTap = viewport.doubleTapZoom(140f, 300f, 14f, 400f, 800f)
        assertEquals(.5f, fromDoubleTap.scale, .0001f)
        val targetWorld = viewport.screenToWorld(140f, 300f)
        val targetAtCenter = fromDoubleTap.screenToWorld(200f, 400f)
        assertEquals(targetWorld.first, targetAtCenter.first, .0001f)
        assertEquals(targetWorld.second, targetAtCenter.second, .0001f)
        val region = ShapeElement(kind = ShapeKind.REGION, x = 0f, y = 0f,
            width = 1000f, height = 1000f, name = "広い")
        val fitted = viewport.fitRegion(region, 400f, 800f)
        assertTrue(fitted.scale in .15f..3f)
        val fittedCenter = fitted.screenToWorld(200f, 400f)
        assertEquals(region.bounds().center.x, fittedCenter.first, .0001f)
        assertEquals(region.bounds().center.y, fittedCenter.second, .0001f)
        val small = ShapeElement(id = "small", kind = ShapeKind.REGION,
            x = 0f, y = 0f, width = 200f, height = 150f, name = "小")
        val expanded = viewport.fitRegion(small, 400f, 800f, pixelsPerDp = 3f)
        assertEquals(1.8f, expanded.scale, .0001f)
        assertFalse("small" in BoardSnapshot(shapes = listOf(small))
            .semanticProjection(expanded.scale, 14f, pixelsPerDp = 3f).collapsedRegions)
    }

    @Test fun projectionSearchAndViewportDoNotEnterUndoHistory() {
        val board = BoardState()
        board.create("Idea", TextKind.BODY, TextColor.INK, 120f, 340f)
        val saved = board.snapshot()
        assertTrue(board.canUndo)
        assertFalse(board.canRedo)

        saved.semanticProjection(.25f, 14f, saved.searchCanvas("idea").map { it.id }.toSet())
        Viewport().cycleZoom(14f, 400f, 800f).doubleTapZoom(200f, 300f, 14f, 400f, 800f)
        assertEquals(saved, board.snapshot())
        assertTrue(board.canUndo)
        assertFalse(board.canRedo)
        assertTrue(board.undo())
        assertTrue(board.elements.isEmpty())
        assertTrue(board.redo())
        assertEquals(saved, board.snapshot())
    }

    private fun testImage(
        id: String,
        x: Float,
        y: Float,
        width: Float = 120f,
        height: Float = 60f,
        altText: String = "",
    ) = ImageElement(
        id = id,
        assetId = "00000000-0000-4000-8000-000000000099",
        x = x,
        y = y,
        width = width,
        height = height,
        intrinsicWidth = width.toInt(),
        intrinsicHeight = height.toInt(),
        altText = altText,
    )

    @Test fun searchMatchesImageAltTextIgnoringCaseAndExcludesBlankAltText() {
        val matched = testImage(
            id = "00000000-0000-4000-8000-000000000001",
            x = 50f, y = 40f, width = 120f, height = 60f,
            altText = "Whiteboard Sketch",
        )
        val padded = testImage(
            id = "00000000-0000-4000-8000-000000000002",
            x = 10f, y = 100f, width = 80f, height = 40f,
            altText = "  sketch note  ",
        )
        val empty = testImage(
            id = "00000000-0000-4000-8000-000000000003",
            x = 0f, y = 0f, altText = "",
        )
        val blankOnly = testImage(
            id = "00000000-0000-4000-8000-000000000004",
            x = 0f, y = 10f, altText = "   \t\n  ",
        )
        val snapshot = BoardSnapshot(images = listOf(padded, empty, blankOnly, matched))

        val matches = snapshot.searchCanvas("SKETCH")
        assertEquals(listOf(matched.id, padded.id), matches.map { it.id })
        assertEquals(matched.bounds(), matches[0].bounds)
        assertFalse(matches[0].region)
        assertEquals(padded.bounds(), matches[1].bounds)
        assertFalse(matches[1].region)

        val blankSnapshot = BoardSnapshot(images = listOf(empty, blankOnly))
        assertTrue(blankSnapshot.searchCanvas("").isEmpty())
        assertTrue(blankSnapshot.searchCanvas("   ").isEmpty())
        assertTrue(blankSnapshot.searchCanvas("\t").isEmpty())
        assertTrue(snapshot.searchCanvas("SKETCH", includeImages = false).isEmpty())
    }

    @Test fun searchOrdersImagesWithTextsAndRegionsByTopLeftAndId() {
        val topImage = testImage(
            id = "00000000-0000-4000-8000-000000000010",
            x = 200f, y = 10f, width = 100f, height = 50f,
            altText = "Alpha diagram",
        )
        val tiedFirstText = TextElement(
            id = "00000000-0000-4000-8000-000000000001",
            text = "alpha first", x = 30f, y = 50f,
        )
        val tiedImage = testImage(
            id = "00000000-0000-4000-8000-000000000002",
            x = 30f, y = 50f, width = 400f, height = 200f,
            altText = "ALPHA tied",
        )
        val tiedRegion = ShapeElement(
            id = "00000000-0000-4000-8000-000000000003",
            kind = ShapeKind.REGION, x = 30f, y = 50f, width = 200f, height = 150f,
            name = "alpha region",
        )
        val rightImage = testImage(
            id = "00000000-0000-4000-8000-000000000004",
            x = 120f, y = 50f, width = 80f, height = 40f,
            altText = "alpha right",
        )
        val snapshot = BoardSnapshot(
            texts = listOf(tiedFirstText),
            shapes = listOf(tiedRegion),
            images = listOf(rightImage, tiedImage, topImage),
        )

        val matches = snapshot.searchCanvas("alpha")
        assertEquals(
            listOf(topImage.id, tiedFirstText.id, tiedImage.id, tiedRegion.id, rightImage.id),
            matches.map { it.id },
        )
        assertEquals(tiedImage.bounds(), matches[2].bounds)
        assertFalse(matches[2].region)
        assertTrue(matches[3].region)

        val focused = Viewport(scale = .25f).focusMatch(matches[2], 400f, 800f)
        assertEquals(.8f, focused.scale, .0001f)
        val (centerX, centerY) = focused.screenToWorld(200f, 800f * .36f)
        assertEquals(tiedImage.bounds().center.x, centerX, .0001f)
        assertEquals(tiedImage.bounds().center.y, centerY, .0001f)
    }

    @Test fun farViewKeepsSearchMatchedImageEvenWhenSmallOrInsideCollapsedRegion() {
        val smallImage = testImage(
            id = "00000000-0000-4000-8000-000000000021",
            x = 10f, y = 10f, width = 40f, height = 40f,
            altText = "small diagram",
        )
        val region = ShapeElement(
            id = "region", kind = ShapeKind.REGION,
            x = 200f, y = 0f, width = 200f, height = 200f, name = "Group",
        )
        val insideImage = testImage(
            id = "00000000-0000-4000-8000-000000000022",
            x = 220f, y = 20f, width = 100f, height = 100f,
            altText = "diagram inside",
        )
        val snapshot = BoardSnapshot(shapes = listOf(region), images = listOf(smallImage, insideImage))

        val far = snapshot.semanticProjection(.25f, 14f)
        assertEquals(SemanticTier.FAR, far.tier)
        assertFalse(far.visible(smallImage.id))
        assertFalse(far.visible(insideImage.id))

        val matchIds = snapshot.searchCanvas("diagram").map { it.id }.toSet()
        assertEquals(setOf(smallImage.id, insideImage.id), matchIds)
        val kept = snapshot.semanticProjection(.25f, 14f, matchIds)
        assertTrue(kept.visible(smallImage.id))
        assertTrue(kept.visible(insideImage.id))
    }
}
