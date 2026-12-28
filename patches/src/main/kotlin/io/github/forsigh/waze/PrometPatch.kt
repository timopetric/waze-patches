package io.github.forsigh.waze

import io.github.forsigh.waze.WazeConstants.COMPATIBILITY_WAZE

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch

private const val PROMET = "Lio/github/forsigh/waze/extension/audioapps/drive/Promet;"

/**
 * Official Slovenian road events from promet.si on the map and ahead on the route, with optional
 * roadworks and road cameras. The switches are in the Forsigh Patches panel; the code is in the
 * settings extension, and the map, route and car hooks are shared with Speed cameras.
 */
@Suppress("unused")
val prometPatch = bytecodePatch(
    name = "Slovenian road events (promet.si)",
    description = "Shows Slovenia's road events from promet.si on the map and warns of those on your route.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_WAZE)
    category("Map & Alerts")

    dependsOn(forsighSettingsPatch, mapOverlayPatch, routeHooksPatch, carTurnCardPatch)

    execute {
        markPresent("promet-si")
        val main = mutableClassDefBy("Lcom/waze/MainActivity;")
        val onCreate = main.methods.singleOrNull { m ->
            m.name == "onCreate" && m.parameterTypes.singleOrNull() == "Landroid/os/Bundle;" &&
                m.returnType == "V" && m.implementation != null
        } ?: throw PatchException("prometPatch: MainActivity.onCreate not found")
        onCreate.addInstructions(0, "invoke-static {}, $PROMET->startNow()V")
        patchLog("prometPatch: road events start on MainActivity.onCreate")
    }
}
