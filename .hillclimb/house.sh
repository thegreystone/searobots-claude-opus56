# house.sh <snapshot> <seed>...: 48 gemini + 32 codex + 32 claude games per seed with league CPU limits, then a summary
. $(dirname $0)/env.sh
export FAST=false
for sd in "${@:2}"; do
  variant $1 $1_g$sd --b gemini --games 48 --seed $sd --minutes 120 > /dev/null &
  variant $1 $1_x$sd --b codex --games 32 --seed $sd --minutes 120 > /dev/null &
  variant $1 $1_c$sd --b claude --games 32 --seed $sd --minutes 120 > /dev/null &
  wait
done
for sd in "${@:2}"; do bash $(dirname $0)/tally.sh $1 $sd; done
