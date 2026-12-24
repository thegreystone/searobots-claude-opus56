# chase.sh <snapshot> <trials>: survival of long chases, any aspect, both torpedo kinds
. $(dirname $0)/env.sh
JOPT="-Dsurprise=true -Dwait=1000 -Daspect=180 -Dranges=1400,1700,2000,2400,2800" run $1 Dodge $2 2 opus,fast | sed "s/^/$1 /"
