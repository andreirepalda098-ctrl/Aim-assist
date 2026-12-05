# PROJECT_STATUS

**Stage:** 8 done, tuning aim stability (branch `aim-assist-v1`)

**Completed:** all 20 features, dark GUI (General/Target/Adjustment/Weapon Filter/Display), per-frame aiming, auto-off when target dies or vanishes

**Architecture:** `AimAssistClient` (tick: lock/target/weapon filter/HUD; frame hook: aiming), `AimConfig` (settings file), `AimScreen` (GUI)

**Aim design:** tick alpha-beta target filter -> frame lerp of filtered point -> dead zone -> time-based share of remaining angle -> speed-up limit -> `Entity.turn`

**Known bugs:** in-game jitter not confirmed fixed, needs test; aiming pauses with F1 (HUD hook)

**Build:** passing on 1.21.11 (Fabric loader 0.18.1, Fabric API 0.141.6, Java 21)

**Next:** user tests latest JAR, send clip + latest.log
