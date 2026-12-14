# P1 Max Digital Crown check

Run from the repository root on a Mac with Xcode and an installed watchOS simulator runtime.

```sh
xcrun simctl list devices available
bash scripts/p1-crown-ui/run.sh "$WATCH_SIMULATOR_UDID"
```

Select a disposable Apple Watch simulator in the first command and set `WATCH_SIMULATOR_UDID` to its identifier. The script boots the simulator and leaves it available for inspection. To shut it down afterwards, run `xcrun simctl shutdown "$WATCH_SIMULATOR_UDID"`.

The host compiles the production `P1Dial.swift` directly. It has no radio, peripheral, iPhone connection or workout side effects. XCTest turns the simulated Crown, changes focus to the mode field, returns to the weight and checks that input still works after closing a sheet. Each `P1 CROWN` line reports the value before and after a simulated quarter turn. If the first turn has no effect, the test tries the opposite direction. A passing test means that each field responded during its sequence. The test does not measure the minimum physical detent on a real Watch.

`testSingleTapSet` runs a simulated two-set workout. It taps Imposta, Avvia, Stop and Salta once each and saves a screenshot of each state in the test result. It checks that the play button has a 44-point minimum target and does not overlap the preceding setup or skip controls.

Use `scripts/test-p1-solo.sh` and `scripts/test-p1-direct-radio.sh` for session and BLE state transitions. Those tests run with synthetic inputs and recorded frames.
