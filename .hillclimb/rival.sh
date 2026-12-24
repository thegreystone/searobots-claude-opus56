# rival.sh <commit> <snapshot>: adds an earlier commit of ours to a snapshot as class old.OpusSubmarine, for head-to-head games
. $(dirname $0)/env.sh
cd $SR; d=target/rival; rm -rf $d; mkdir -p $d; git archive $1 src/main/java | tar -x -C $d
mkdir -p $d/se/hirt/searobots/sub/opus56/old
for f in $d/src/main/java/se/hirt/searobots/sub/opus56/*.java; do sed 's/^package se.hirt.searobots.sub.opus56;/package se.hirt.searobots.sub.opus56.old;/; s/import static se.hirt.searobots.sub.opus56\./import static se.hirt.searobots.sub.opus56.old./; s/import se.hirt.searobots.sub.opus56\./import se.hirt.searobots.sub.opus56.old./' $f > $d/se/hirt/searobots/sub/opus56/old/$(basename $f); done
$JH/javac --release 25 -proc:none -nowarn -cp "$API;$ENG" -d target/snap/$2 $d/se/hirt/searobots/sub/opus56/old/*.java && ls target/snap/$2/se/hirt/searobots/sub/opus56/old | wc -l
