# PROJECT_STATUS

**Stage:** 8 done, adding Web Placer and Drainer (branch `aim-assist-v1`)

**Completed:** all 20 features, dark GUI, per-frame aiming, lock ends only on target death / Aim Assist off, aim pauses out of range / hidden / out of view, auto-off on target pearl or teleport, Aim View switch, Web Placer, Drainer

**Architecture:** `AimAssistClient` (tick: lock/target/weapon filter/HUD; frame hook: aiming), `Placer` (Web Placer + Drainer: task that turns the view, places, restores slot), `AimConfig` (settings file), `AimScreen` (GUI)

**Web Placer:** press the hotbar number key of a cobweb slot while a target is locked -> web at the target's feet

**Drainer:** water source placed near the locked target (it held a water bucket) -> empty bucket first, cobweb as backup

**Known bugs:** needs in-game and server test; aiming pauses with F1 (HUD hook)

**Build:** see latest CI run on the branch

**Next:** user tests the latest JAR
