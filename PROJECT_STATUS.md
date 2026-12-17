# PROJECT_STATUS

**Stage:** 26.3 port (branch `aim-assist-26.3`, Minecraft 26.3)

**Same features as `aim-assist-v1` (1.21.11):** all 20 features, dark GUI, per-frame aiming, lock ends only on target death / Aim Assist off, pauses (lock kept) out of range / hidden / out of view / any open screen / target ender pearl in flight, Aim View switch

**Differences from 1.21.11:** Java 25, Loom 1.17 `net.fabricmc.fabric-loom` (no remap), Fabric API 0.168.0+26.3, `KeyMappingHelper` instead of `KeyBindingHelper`

**Known bugs:** port is built from the 1.21.11 code; renamed 26.3 classes are fixed from compiler errors, see CI

**Build:** see latest CI run on the branch

**Next:** user tests the 26.3 JAR
