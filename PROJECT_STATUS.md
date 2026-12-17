# PROJECT_STATUS

**Stage:** 8 done, pause features added (branch `aim-assist-v1`, Minecraft 1.21.11)

**Completed:** all 20 features, dark GUI, per-frame aiming, lock ends only on target death / Aim Assist off, aim pauses (lock kept) out of range / hidden / out of view / any open screen / target ender pearl in flight, Aim View switch

**Pauses:** any open screen (inventory, chest, menus) pauses, resumes when closed. A pearl thrown by the locked player pauses until the pearl has landed, then the same target is aimed at again (also after a far teleport)

**Architecture:** `AimAssistClient` (tick: lock/target/pauses/HUD; frame hook: aiming), `AimConfig` (settings file), `AimScreen` (GUI)

**Known bugs:** needs in-game and server test; aiming pauses with F1 (HUD hook)

**Build:** see latest CI run on the branch

**Next:** user tests the JAR; port to 26.3 on branch `aim-assist-26.3`
