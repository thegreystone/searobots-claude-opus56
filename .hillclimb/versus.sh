# versus.sh <snapshot> <tag> <seed>...: 64 games per seed against the rival compiled into the snapshot ($JOPT applies to both)
. $(dirname $0)/env.sh; export FAST=false
for sd in "${@:3}"; do variant $1 $2_$sd --b se.hirt.searobots.sub.opus56.old.OpusSubmarine --games 64 --seed $sd --minutes 120 > /dev/null 2>&1; done
cat $(for sd in "${@:3}"; do echo $SR/target/logs/$2_$sd/*.log; done) | grep ^RESULT | awk -v t=$2 '{c[$2]++; r[$2"/"$3]++} END{printf "%s %d-%d-%d ", t, c["WIN"], c["LOSS"], c["DRAW"]; for (k in r) printf " %s %d", k, r[k]; print ""}'
