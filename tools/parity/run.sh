#!/bin/sh
# Compiles the real SoundAnalyzer.kt (pure Kotlin) with the Kotlin compiler bundled in Gradle and checks it finds the
# same events as tools/sound-sim.js on the same synthetic nights. Usage: sh tools/parity/run.sh
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd); OUT=${TMPDIR:-/tmp}/nw-parity; mkdir -p "$OUT"
LIB=$(dirname "$(dirname "$(readlink -f "$(command -v gradle)")")")/lib
CP=$(ls "$LIB"/*.jar | tr '\n' ':'); STD=$(ls "$LIB"/kotlin-stdlib-[0-9]*.jar | head -1)
java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -classpath "$STD" -d "$OUT/cls" \
  "$ROOT/app/src/main/java/com/nightwise/app/SoundAnalyzer.kt" "$ROOT/tools/parity/Parity.kt" 2>&1 | grep -v "^Picked up" || true
for cfg in "SEED=7" "SEED=13" "SEED=29" "BG=4" "SN=0.4"; do
  env $cfg DUMP="$OUT/n" node "$ROOT/tools/sound-sim.js" > /dev/null
  K=$(java -cp "$OUT/cls:$STD" ParityKt "$OUT/n.pcm" 2>/dev/null | grep -v "^Picked up")
  node -e "const j=require('$OUT/n.json').filter(x=>x[0]!=='move'),k=$K;const ok=j.length===k.length&&j.every((x,i)=>x[0]===k[i][0]&&Math.abs(x[1]-k[i][1])<=.15);
    console.log('$cfg', ok?'PARITY OK ('+j.length+' events)':'MISMATCH\n JS '+JSON.stringify(j)+'\n KT '+JSON.stringify(k));if(!ok)process.exitCode=1"
done
