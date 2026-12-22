plugins {
    id("dev.kikugie.stonecutter")
}

// The version that src/ is in now. Change it with the "Set active project to ..." tasks.
stonecutter active "26.3"

// Class renames, applied to the code when it is built (or switched) for an older version. The whole word must match.
stonecutter parameters {
    replacements {
        // Mojang renamed ResourceLocation to Identifier in 1.21.11
        regex(current.parsed < "1.21.11") {
            replace("\\bIdentifier\\b", "ResourceLocation", "\\bResourceLocation\\b", "Identifier")
        }
        // Mojang renamed ClickType to ContainerInput in 26.1
        regex(current.parsed < "26.1") {
            replace("\\bContainerInput\\b", "ClickType", "\\bClickType\\b", "ContainerInput")
        }
        // 26.3 moved the HUD out of Gui into the new Hud class
        regex(current.parsed < "26.3") {
            replace("\\bHud\\b", "Gui", "\\bGui\\b", "Hud")
        }
    }
}
