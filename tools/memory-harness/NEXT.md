# Memory agent — where this stands

Build/run (tools: JDK17 + kotlinc in /workspace/tc):
  export JAVA_HOME=/workspace/tc/jdk-17.0.21.1+2; export PATH=$JAVA_HOME/bin:$PATH
  CP="lib/kotlinx-serialization-json-jvm-1.7.3.jar:lib/kotlinx-serialization-core-jvm-1.7.3.jar"
  /workspace/tc/kotlinc/bin/kotlinc -nowarn -cp "$CP" -Xplugin=/workspace/tc/kotlinc/lib/kotlinx-serialization-compiler-plugin.jar -d /tmp/out $(find src test harness -name '*.kt')
  java -Dfile.encoding=UTF-8 -cp "/tmp/out:$CP:/workspace/tc/kotlinc/lib/kotlin-stdlib.jar" io.shubham0204.smollmandroid.memory.harness.MainKt
  (add `debug` as an argument for the debug dump)

State: 39/39 harness checks pass.

Done: Model, Text (offset-preserving), Segmenter, Classifier, Days, Facts (extractor + FactService
fact/history/assumption with is_stale), Entities (resolver + Importance), Capture (idempotent per
messageUid, contradiction, resolve), Deletion, Store interface, Memory facade, MemorySeed, SeedFacts,
packs: Time, History, Relations, Importance, Summary, Entity, Privacy.

Next, in order:
1. MemoryBridge (three calls: onUserMessage, onAssistantReply, handle) + pendingQuestion/applyAnswer surface.
2. BackupPack: full export/import JSON of every table + app DB snapshot injected by the app agent.
3. QualityPack: per-intent follow-up/fallback counters, ranked fix list.
4. ChunkingPack (overlapping chunks over segments), HierarchyPack, LongContextPack (rolling summary + retrieval with dates).
5. Room store: MemoryEntities/MemoryDao/MemoryDatabase/MemoryRoomStore with the audited schema
   (fact.live_key UNIQUE, value only in fact_version, segment_tag, indices).
6. JUnit versions of the harness checks in app/src/test/java/.../memory/.
7. Then: 3000-word doc, 40-turn test (fact at turn 3 asked at 38), chunk-boundary test, integration chain.
