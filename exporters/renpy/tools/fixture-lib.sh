# Shared by fixture.sh and fixture-level5.sh (E30): the paths of the SDK image and the two helpers that make a project of the fixture
# game with the plugin in it and run the engine once under Xvfb at the virtual size. Sourced, never run.
sdk=/opt/renpy
python=$sdk/lib/py3-linux-x86_64/python
repo=/repo/exporters
export PYTHONDONTWRITEBYTECODE=1 SDL_AUDIODRIVER=dummy RENPY_RENDERER=sw RENPY_SKIP_SPLASHSCREEN=1
export FIXTURE_CONFORMANCE=$repo/conformance

# project <folder>: a project of its own (the engine writes .rpyc, cache and saves next to the game): the fixture game, the plugin,
# and the silent sound the story and the audio session play (written at run time, so that the repository holds no audio asset).
project() {
  rm -rf "$1"
  mkdir -p "$1/game/shipcheck" "$1/game/audio"
  cp -R "$repo/renpy/fixture-project/game/." "$1/game/"
  cp -R "$repo/renpy/shipcheck/." "$1/game/shipcheck/"
  "$python" -I "$repo/renpy/tools/make_wav.py" "$1/game/audio"
  mv "$1/game/audio/a.wav" "$1/game/audio/door.wav"
  rm -f "$1/game/audio/b.wav"
}

# engine <project> <seconds> <result file> <engine arguments...>: one run under Xvfb at the virtual size; the output is <result file>.log.
engine() {
  folder=$1
  seconds=$2
  result=$3
  shift 3
  status=0
  FIXTURE_RESULT=$result timeout "$seconds" sh "$repo/renpy/tools/xvfb-exec.sh" 1280x720x24 "$sdk/renpy.sh" "$folder" "$@" > "$result.log" 2>&1 || status=$?
  if [ "$status" != 0 ]; then
    tail -n 40 "$result.log" >&2
    echo "the engine ended with status $status ($*)" >&2
    exit 1
  fi
}
