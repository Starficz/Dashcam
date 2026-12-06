package org.starficz.dashcam.patches

import com.fs.starfarer.api.Global
import kotlin.math.cos
import kotlin.math.sin
import org.lwjgl.util.vector.Vector2f
import org.lwjgl.util.vector.Vector3f
import org.starficz.dashcam.DashcamCombatPlugin
import org.starficz.dashcam.util.ReflectionUtils.set
import patchlib.api.context.AfterContext
import patchlib.api.context.BeforeContext
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Before
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall

/**
 * Compatibility patches for GraphicsLib (`zz GraphicsLib`) when the combat camera is rotated. Without GraphicsLib
 * installed these classes never load and the patches do nothing (zero compile-time dependency).
 *
 * GraphicsLib's offscreen world-space FBO projections (`renderForeground`, `drawNormalMaps`, `drawSurfaceMaps`,
 * `drawDistortion`) are rotated and un-widened automatically by [GlOrthoPatch] / [FastRenderingOrthoPatch] via
 * [DashcamCombatPlugin.afterOrtho]. The patches below rotate the remaining screen-space quantities that do not flow
 * through the GL projection matrix:
 *  1. `ShaderLib.transformWorldToScreen(Vector2f)` — light and lens screen positions.
 *  2. `LightShader.drawNormalMaps(ViewportAPI)` — tangent-space normal rotation uniform (`2dtangent.frag` `data.x`)
 *     plus invalidating `lastAngle` once per frame so a changing camera angle is never skipped by the per-sprite cache.
 *  3. `LightShader.drawLights(ViewportAPI)` — cone light arcs (`getArcStart`/`getArcEnd`) and directional sun light
 *     XY directions (`getDirection`).
 *  4. `DistortionShader.drawDistortion(ViewportAPI)` — distortion vector facing (`getFacing`) and arc limits.
 */
@Patch(target = ClassMatch(typeName = "org.dark.shaders.util.ShaderLib"))
object GraphicsLibShaderLibPatch {

    @JvmStatic
    @After(target = MethodMatch(methodName = "transformWorldToScreen", parameterTypes = [Vector2f::class]))
    fun afterTransformWorldToScreen(context: AfterContext) {
        val camera = activeGraphicsLibCamera() ?: return
        val world = context.getArg(0) as? Vector2f ?: return
        val screen = camera.worldToScreen(world)
        val scale = Global.getSettings().screenScaleMult
        context.returnValue = Vector2f(screen.x * scale, screen.y * scale)
    }
}

@Patch(target = ClassMatch(typeName = "org.dark.shaders.light.LightShader"))
object GraphicsLibLightShaderPatch {

    private var lastAngleResetFailed = false

    @JvmStatic
    @Before(target = MethodMatch(methodName = "drawNormalMaps", parameterCount = 1))
    fun beforeDrawNormalMaps(context: BeforeContext) {
        if (!DashcamCombatPlugin.onGameThread()) return
        if (DashcamCombatPlugin.current() == null) return
        if (lastAngleResetFailed) return
        val self = context.self ?: return
        // Always invalidate LightShader's cached lastAngle so the first sprite of every frame pushes the current
        // camera rotation (including on the frame Dashcam turns back off to 0 deg).
        try {
            self.set("lastAngle", Float.NaN)
        } catch (error: Throwable) {
            lastAngleResetFailed = true
            Global.getLogger(GraphicsLibLightShaderPatch::class.java)
                .warn("Dashcam: cannot reset LightShader.lastAngle", error)
        }
    }

    /**
     * `2dtangent.frag` rotates tangent-space normals by `-data.x` degrees to match the sprite's on-screen CCW angle.
     * Under a rotated camera every sprite is rotated by `spriteAngle + camera.rotationDegrees`, so add the view angle
     * to `data.x` (`glUniform4f` arg 1). Matching without an owner works under both LWJGL and Fast Rendering's GL20 bridge.
     */
    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawNormalMaps", parameterCount = 1),
        call = MethodMatch(methodName = "glUniform4f", parameterCount = 5)
    )
    fun redirectNormalUniform(context: MethodCallContext) {
        val camera = activeGraphicsLibCamera()
        if (camera != null) {
            val angle = context.getCallArg(1) as Float
            context.setCallArg(1, angle + camera.rotationDegrees)
        }
        context.call()
    }

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawLights", parameterCount = 1),
        call = MethodMatch(methodName = "getArcStart", parameterCount = 0)
    )
    fun redirectLightArcStart(context: MethodCallContext) {
        val raw = context.call() as Float
        val camera = activeGraphicsLibCamera()
        context.setResult(if (camera != null) wrap360(raw + camera.rotationDegrees) else raw)
    }

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawLights", parameterCount = 1),
        call = MethodMatch(methodName = "getArcEnd", parameterCount = 0)
    )
    fun redirectLightArcEnd(context: MethodCallContext) {
        val raw = context.call() as Float
        val camera = activeGraphicsLibCamera()
        context.setResult(if (camera != null) wrap360(raw + camera.rotationDegrees) else raw)
    }

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawLights", parameterCount = 1),
        call = MethodMatch(methodName = "getDirection", parameterCount = 0)
    )
    fun redirectLightDirection(context: MethodCallContext) {
        val dir = context.call() as? Vector3f
        val camera = activeGraphicsLibCamera()
        if (dir == null || camera == null) {
            context.setResult(dir)
            return
        }
        val rad = Math.toRadians(camera.rotationDegrees.toDouble())
        val cs = cos(rad).toFloat()
        val sn = sin(rad).toFloat()
        context.setResult(Vector3f(dir.x * cs - dir.y * sn, dir.x * sn + dir.y * cs, dir.z))
    }
}

@Patch(target = ClassMatch(typeName = "org.dark.shaders.distortion.DistortionShader"))
object GraphicsLibDistortionShaderPatch {

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawDistortion", parameterCount = 1),
        call = MethodMatch(methodName = "getFacing", parameterCount = 0)
    )
    fun redirectDistortionFacing(context: MethodCallContext) {
        val raw = context.call() as Float
        val camera = activeGraphicsLibCamera()
        context.setResult(if (camera != null) raw + camera.rotationDegrees else raw)
    }

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawDistortion", parameterCount = 1),
        call = MethodMatch(methodName = "getArcStart", parameterCount = 0)
    )
    fun redirectDistortionArcStart(context: MethodCallContext) {
        val raw = context.call() as Float
        val camera = activeGraphicsLibCamera()
        context.setResult(if (camera != null) wrap360(raw + camera.rotationDegrees) else raw)
    }

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "drawDistortion", parameterCount = 1),
        call = MethodMatch(methodName = "getArcEnd", parameterCount = 0)
    )
    fun redirectDistortionArcEnd(context: MethodCallContext) {
        val raw = context.call() as Float
        val camera = activeGraphicsLibCamera()
        context.setResult(if (camera != null) wrap360(raw + camera.rotationDegrees) else raw)
    }
}

private fun activeGraphicsLibCamera(): DashcamCombatPlugin? {
    if (!DashcamCombatPlugin.onGameThread()) return null
    return DashcamCombatPlugin.current()?.takeIf { it.frameActive }
}

private fun wrap360(degrees: Float): Float = ((degrees % 360f) + 360f) % 360f
