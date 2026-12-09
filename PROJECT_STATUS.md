# PROJECT_STATUS

**Stage:** 8 done, refining lock behavior (branch `aim-assist-v1`)

**Completed:** all 20 features, dark GUI, per-frame aiming, auto-off when target dies/vanishes, lock only ends on target death or Aim Assist off, aim pauses (lock kept) out of range / behind walls / out of view, auto-off on target ender pearl or teleport, Aim View switch (Front only / All around)

**Architecture:** `AimAssistClient` (tick: lock/target/weapon filter/HUD; frame hook: aiming), `AimConfig` (settings file), `AimScreen` (GUI)

**Known bugs:** needs in-game and server test; aiming pauses with F1 (HUD hook)

**Build:** see latest CI run on the branch

**Next:** user tests the latest JAR
