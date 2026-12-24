# Fast local build: javac against the published jars, no Maven round trip.
export SR=C:/Users/Marcus/git/me/searobots-ai-league-subs/searobots-claude-opus56
export MSYS2_ARG_CONV_EXCL="*"
export M2=C:/Users/Marcus/.m2/repository/se/hirt/searobots
export JH=/c/Java/JDKs/jdk-25.0.2/bin
export API=$M2/searobots-api/0.1.5/searobots-api-0.1.5.jar
export ENG=$M2/searobots-engine/0.1.5/searobots-engine-0.1.5.jar
build() { ( cd $SR && mkdir -p target/dev && $JH/javac --release 25 -proc:none -nowarn -cp "$API;$ENG" -d target/dev $(find src/main/java src/test/java -name '*.java' ! -name '*Test.java') ); }
run() { ( cd $SR && $JH/java -Xmx6g -XX:+UseParallelGC -Dworlds=$SR/target/worlds -Dfast=${FAST:-true} -cp "$SR/target/dev;$API;$ENG" "$@" ); }
