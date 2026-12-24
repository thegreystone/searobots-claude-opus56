# Fast local build: javac against the published jars, no Maven round trip.
export SR=C:/Users/Marcus/git/me/searobots-ai-league-subs/searobots-claude-opus56
export MSYS2_ARG_CONV_EXCL="*"
export M2=C:/Users/Marcus/.m2/repository/se/hirt/searobots
export JH=/c/Java/JDKs/jdk-25.0.2/bin
export API=$M2/searobots-api/0.1.5/searobots-api-0.1.5.jar
export ENG=$M2/searobots-engine/0.1.5/searobots-engine-0.1.5.jar
export PK=se.hirt.searobots.sub.opus56
# build [name]: compile into target/snap/<name> so running batches keep their own classes
build() { ( cd $SR && rm -rf target/snap/${1:-dev} && mkdir -p target/snap/${1:-dev} && $JH/javac --release 25 -proc:none -nowarn -cp "$API;$ENG" -d target/snap/${1:-dev} $(find src/main/java src/test/java -name '*.java' ! -name '*Test.java') ); }
# run <name> <MainClass> args...
run() { local s=$1 m=$2; shift 2; ( cd $SR && $JH/java -Xmx8g -XX:+UseParallelGC $JOPT -Dworlds=$SR/target/worlds -Dfast=${FAST:-true} -cp "$SR/target/snap/$s;$API;$ENG" $PK.$m "$@" ); }
# arena <name> args...: background-friendly arena run, output to target/out/<name>.txt
arena() { local s=$1; shift; mkdir -p $SR/target/out; run $s Arena --logs $SR/target/logs/$s "$@" > $SR/target/out/$s.txt 2>&1; cat $SR/target/out/$s.txt; }
# variant <snapshot> <tag> args...: arena run of a snapshot with its own output name (use with --set)
variant() { local s=$1 t=$2; shift 2; mkdir -p $SR/target/out; run $s Arena --logs $SR/target/logs/$t "$@" > $SR/target/out/$t.txt 2>&1; head -1 $SR/target/out/$t.txt; }
# trace <snapshot> <game> <minutes>: one gemini game of seed 1 with probe, to target/g<game>.txt and target/probe<game>.txt
trace() { ( cd $SR; $JH/java -Xmx4g -Dprobe=target/probe$2.txt -Dworlds=$SR/target/worlds -Dfast=true -cp "$SR/target/snap/$1;$API;$ENG" $PK.Arena --a Probe --b gemini --games 24 --seed 1 --minutes $3 --game $2 > target/g$2.txt 2>&1 ); }
# rebench <snapshot>: gives an older snapshot the current version of the duel bench, as <snapshot>t
rebench() { ( cd $SR && rm -rf target/snap/${1}t && cp -r target/snap/$1 target/snap/${1}t && $JH/javac --release 25 -proc:none -nowarn -cp "$API;$ENG;target/snap/${1}t" -d target/snap/${1}t src/test/java/se/hirt/searobots/sub/opus56/Dodge.java ); }
