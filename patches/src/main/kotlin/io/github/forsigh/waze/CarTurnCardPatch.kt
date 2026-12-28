package io.github.forsigh.waze

import io.github.forsigh.waze.WazeConstants.COMPATIBILITY_WAZE

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val CAMERA_CAR = "Lio/github/forsigh/waze/extension/audioapps/drive/PrometCameraCar;"

/**
 * What Waze's car screen is about to draw, for the road camera picture on its turn card. The hook sits
 * in the car library, whose names Waze keeps, right after the screen hands over its template: Waze's
 * own screens are renamed with every version.
 */
internal val carTurnCardPatch = bytecodePatch(
    name = null,
    description = "Lets a road camera picture take the junction image of the car's turn card.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_WAZE)
    dependsOn(forsighSettingsPatch)

    execute {
        val wrapper = mutableClassDefBy("Landroidx/car/app/Screen;").methods.singleOrNull { m ->
            m.name == "getTemplateWrapper" && m.parameterTypes.isEmpty() && m.implementation != null
        } ?: throw PatchException("carTurnCardPatch: Screen.getTemplateWrapper not found")
        val instructions = wrapper.implementation!!.instructions.toList()
        val call = instructions.indexOfFirst {
            (it as? ReferenceInstruction)?.reference?.toString()?.contains("->onGetTemplate()") == true
        }
        val result = instructions.getOrNull(call + 1)
        if (call < 0 || result?.opcode != Opcode.MOVE_RESULT_OBJECT) {
            throw PatchException("carTurnCardPatch: onGetTemplate is not called where it was")
        }
        val template = (result as OneRegisterInstruction).registerA
        wrapper.addInstructions(
            call + 2,
            "invoke-static {p0, v$template}, $CAMERA_CAR->template(Ljava/lang/Object;Ljava/lang/Object;)V",
        )
        patchLog("carTurnCardPatch: the car screen's template is seen before it is drawn")
    }
}
