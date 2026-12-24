# angles.sh <snapshot> <torp> <trials> [angles]: duel survival by angle off the bow
. $(dirname $0)/env.sh
for a in ${4:-0 30 60 90 120 150 180}; do JOPT="-Dsurprise=true -Dwait=500 -Dfixed=$a -Dranges=${RANGES:-1200,1500,1800,2200}" run $1 Dodge $3 2 $2 | tail -1 | sed "s/^/$1 off bow $a: /; s/salvo 2 untouched%\/alive% ://"; done
