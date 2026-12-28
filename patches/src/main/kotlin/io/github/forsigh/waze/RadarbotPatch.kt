package io.github.forsigh.waze

import io.github.forsigh.waze.WazeConstants.COMPATIBILITY_WAZE

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

/**
 * Radarbot's fixed speed cameras, drawn by the extension in `extensions/waze/audio-apps`.
 *
 * The runtime classes ship with the settings extension, so this row only has to start the feed and
 * hand the car session over. The switch itself is the panel's (`radars_on` in `forsigh_settings`),
 * which is why nothing here reads an option: a build that carries this row carries the feed, and the
 * panel decides whether it runs.
 */
private const val RADARS = "Lio/github/forsigh/waze/extension/audioapps/radars/Radars;"

@Suppress("unused")
val radarbotPatch = bytecodePatch(
    name = "Speed cameras",
    description = "Shows fixed speed cameras from Radarbot, on the phone and Android Auto.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_WAZE)
    category("Map & Alerts")

    // The extension dex, the panel and the switch all come from the settings patch.
    dependsOn(forsighSettingsPatch, mapOverlayPatch, routeHooksPatch)

    execute {
        markPresent("radars")

        // Launch is the reliable start: the server config sync can be minutes late on a bad network.
        val main = mutableClassDefBy("Lcom/waze/MainActivity;")
        val onCreate = main.methods.singleOrNull { method ->
            method.name == "onCreate" &&
                method.parameterTypes.singleOrNull() == "Landroid/os/Bundle;" &&
                method.returnType == "V" &&
                method.implementation != null
        } ?: throw PatchException("radarbotPatch: MainActivity.onCreate not found")

        onCreate.addInstructions(0, "invoke-static {}, $RADARS->startNow()V")
        patchLog("radarbotPatch: feed starts on MainActivity.onCreate")

        hookBannerArbiter()
    }
}

private const val WAZE_CAMERAS = "Lio/github/forsigh/waze/extension/audioapps/radars/WazeCameras;"

/**
 * The banner arbiter reports Waze's own camera alerts, so the extension learns which cameras Waze
 * already shows itself. The shared map marker hooks live in MapOverlayPatch.
 */
private fun app.morphe.patcher.patch.BytecodePatchContext.hookBannerArbiter() {
    // The banner arbiter's pick (the method logging this string) gets every alert Waze weighs.
    val marker = "Highest alert priority: "
    val arbiter = mutableClassDefBy("Lcom/waze/ap/b/j;").methods.singleOrNull { m ->
        m.implementation?.instructions?.any {
            (it as? com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)?.reference?.toString() == marker
        } == true
    } ?: throw PatchException("radarbotPatch: no banner arbiter logging \"$marker\"")
    if (arbiter.parameterTypes.getOrNull(1) != "Ljava/util/List;") {
        throw PatchException("radarbotPatch: banner arbiter takes ${arbiter.parameterTypes}")
    }
    arbiter.addInstructions(0, "invoke-static {p1}, $WAZE_CAMERAS->seen(Ljava/util/List;)V")
    patchLog("radarbotPatch: banner arbiter hooked")
}
