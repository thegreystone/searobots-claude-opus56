# terrain.sh <snapshot> <trials>: survival of a surprise pair in real terrain, random spot and heading
. $(dirname $0)/env.sh
JOPT="-Dterrain=true -Dsurprise=true -Dwait=${WAIT:-600} -Dranges=${RANGES:-1300,1700,2100,2500}" run $1 Dodge $2 2 ${TORP:-opus,fast} | sed "s/^/$1 /"
