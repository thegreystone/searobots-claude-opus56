# tally.sh <snapshot> <seed>: W-L-D per opponent, and every game that was not won
cd "$(dirname "$0")/.."
for o in g x c; do d=target/logs/$1_$o$2; echo "$1 seed $2 $o: $(ls $d | grep -c WIN)-$(ls $d | grep -c LOSS)-$(ls $d | grep -c DRAW)  $(grep -h ^RESULT $d/*.log | grep -v WIN | awk '{print $2"/"$3}' | sort | uniq -c | tr -s ' \n' ' ') cpuMax $(grep -h ^RESULT $d/*.log | grep -o 'cpu [0-9]*' | cut -d' ' -f2 | sort -n | tail -1)"; done
