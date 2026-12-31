# The checks of the main loop: bash check.sh test gate, or bash check.sh test loop. Everything around the main loop is a fake: no sound, screens or lights.
cd "$(dirname "$0")"
export NOVA_DATA="$PWD/data"; mkdir -p data
cp ../base.ratel ../linux.ratel ../away.ratel ../words.ratel ../hearing.ratel ../desk.ratel ../nova.ratel ../memory.ratel ../back.ratel .
python fake_router.py
../../ratel/ratel.exe "${1:-test}" ${2:-gate}.ratel
