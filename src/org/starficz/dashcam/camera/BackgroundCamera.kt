package org.starficz.dashcam.camera

import com.fs.starfarer.api.Global
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.lazywizard.lazylib.ext.minus
import org.lazywizard.lazylib.ext.plus
import org.lazywizard.lazylib.ext.rotate
import org.lwjgl.opengl.GL11
import org.lwjgl.util.vector.Vector2f
import org.magiclib.kotlin.getUnitVectorAtDegreeAngle
import org.starficz.dashcam.DashcamSettings
import org.starficz.dashcam.util.DampedSpring

/**
 * The background pass: the background image, background planets and vanilla's three parallax starfield layers
 * (stars and dust moving at 1, 1/2 and 1/4 of the camera's motion). Vanilla draws it in its own screen-pixel-scale
 * projection whose lower-left corner is its camera centre minus half the screen, and spawns starfield particles only
 * inside the screen rectangle.
 *
 * Here the corner follows the corrected camera centre C instead of vanilla's (so the layers move with the camera
 * actually shown: rotated look-ahead, teleport glide), and:
 *  - rotateBackground on: the whole pass rotates with the view about the screen centre. The starfield spawn region is
 *    widened to cover the rotated corners, so stars keep their natural size and parallax speed; only the static image
 *    is scaled up to cover them.
 *  - rotateBackground off: the pass stays upright, as with vanilla's fixed camera. Its corner is accumulated from the
 *    camera's world motion turned into screen axes, so it scrolls the way the world moves on screen and turning the
 *    view does not move it.
 */
class BackgroundCamera {
    private val settings = DashcamSettings

    /** 0 = background image unscaled, 1 = scaled up to cover the rotated screen. */
    private var imageBlend = 0f
    private val imageSpring = DampedSpring()
    /** rotateBackground off: the accumulated corner, and C when it was last advanced. */
    private var uprightCorner: Vector2f? = null
    private val lastCameraCentre = Vector2f()
    /** This frame's corner (null: vanilla's is used unchanged), computed once per frame by [prepare]. */
    private var corner: Vector2f? = null
    private var prepared = false
    private var rotating = false
    private var rotationDegrees = 0f

    /** Once per rendered frame: eases the image scale in or out with the rotation. */
    fun update(wantRotation: Boolean, amount: Float) {
        val goal = if (wantRotation) 1f else 0f
        imageBlend = if (settings.smoothTime > 0f) goal + imageSpring.step(imageBlend - goal, settings.smoothTime, amount) else goal
        if (abs(goal - imageBlend) < 0.001f) {
            imageBlend = goal
            imageSpring.reset()
        }
    }

    /** After the world render: the next frame computes a new corner. */
    fun endFrame() {
        prepared = false
    }

    /**
     * The background corner for this frame, or null to leave vanilla's. Called from the first background hook
     * (updateStarfield) and again from renderBG; only the first call of a frame computes it.
     */
    fun prepare(vanillaLeft: Float, vanillaBottom: Float, active: Boolean, cameraCentre: Vector2f, rotation: Float): Vector2f? {
        if (prepared) return corner
        prepared = true
        rotationDegrees = rotation
        if (!active) {
            uprightCorner = null
            corner = null
            return null
        }
        rotating = settings.rotateBackground
        if (rotating) {
            uprightCorner = null
            corner = Vector2f(cameraCentre.x - screenWidth / 2f, cameraCentre.y - screenHeight / 2f)
        } else {
            val upright = uprightCorner
            if (upright == null) {
                uprightCorner = Vector2f(vanillaLeft, vanillaBottom)
            } else {
                upright.set(upright + (cameraCentre - lastCameraCentre).rotate(rotationDegrees))
            }
            lastCameraCentre.set(cameraCentre)
            corner = Vector2f(uprightCorner)
        }
        return corner
    }

    /**
     * The region (x, y, width, height) updateStarfield should spawn particles in, or null for vanilla's. Layer k of
     * the starfield uses the region's corner divided by k (k = 1, 2, 4) and needs a margin m beyond the screen on each
     * side to fill the rotated corners, so the corner moves out by 4m and the size grows by 5m.
     */
    fun starfieldRegion(width: Float, height: Float): FloatArray? {
        val corner = corner ?: return null
        if (!rotating) return floatArrayOf(corner.x, corner.y, width, height)
        val axis = rotationDegrees.getUnitVectorAtDegreeAngle()
        val marginX = (width * abs(axis.x) + height * abs(axis.y) - width) / 2f
        val marginY = (width * abs(axis.y) + height * abs(axis.x) - height) / 2f
        return floatArrayOf(corner.x - 4f * marginX, corner.y - 4f * marginY, width + 5f * marginX, height + 5f * marginY)
    }

    /** Before renderBG: moves vanilla's background projection to our corner and, when rotating, rotates it. */
    fun applyProjection(vanillaLeft: Float, vanillaBottom: Float) {
        val corner = corner ?: return
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glTranslatef(vanillaLeft - corner.x, vanillaBottom - corner.y, 0f)
        if (rotating) {
            val pivot = corner + Vector2f(screenWidth / 2f, screenHeight / 2f)
            GL11.glTranslatef(pivot.x, pivot.y, 0f)
            GL11.glRotatef(rotationDegrees, 0f, 0f, 1f)
            GL11.glTranslatef(-pivot.x, -pivot.y, 0f)
        }
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
    }

    /** Wraps the background image draw inside renderBG: scaled up about the screen centre to cover the rotated corners. */
    fun drawImage(x: Float, y: Float, imageWidth: Float?, imageHeight: Float?, draw: (Float, Float) -> Unit) {
        val corner = corner
        if (corner == null || !rotating || imageBlend <= 0f || imageWidth == null || imageHeight == null) {
            draw(x, y)
            return
        }
        // Vanilla shows a random screen-sized crop of the (usually 2048 x 2048) image, which may sit at its edge.
        // Centring the crop lets the image cover the rotated screen unscaled whenever its shorter side reaches the
        // screen diagonal; otherwise it is scaled up just enough. Both ease in with the rotation.
        val pivot = corner + Vector2f(screenWidth / 2f, screenHeight / 2f)
        val drawX = x + (pivot.x - imageWidth / 2f - x) * imageBlend
        val drawY = y + (pivot.y - imageHeight / 2f - y) * imageBlend
        val cover = max(1f, hypot(screenWidth, screenHeight) / min(imageWidth, imageHeight))
        if (cover <= 1f) {
            draw(drawX, drawY)
            return
        }
        val scale = 1f + (cover - 1f) * imageBlend
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glPushMatrix()
        GL11.glTranslatef(pivot.x, pivot.y, 0f)
        GL11.glScalef(scale, scale, 1f)
        GL11.glTranslatef(-pivot.x, -pivot.y, 0f)
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        try {
            draw(drawX, drawY)
        } finally {
            GL11.glMatrixMode(GL11.GL_PROJECTION)
            GL11.glPopMatrix()
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
        }
    }

    /** Whether the background image scale is still easing (keeps the frame active while it does). */
    val imageScaled: Boolean get() = imageBlend > 0f

    private val screenWidth get() = Global.getSettings().screenWidth
    private val screenHeight get() = Global.getSettings().screenHeight
}
