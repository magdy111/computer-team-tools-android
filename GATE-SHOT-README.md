# Gate screenshot — one commit, no app source change

What it does: installs the **published** `DeviceLog-1.7.37.apk` on an emulator, hands it a cached
manifest whose `minVersion` is 70 (so the gate triggers), takes the phone offline, and saves three
screenshots of the real gate screen.

No app source is touched, so the CI copy of `app/` keeps its instrumentation hooks and the web
assets stay the web agent's. The only reason the gate shows is a cached manifest, which is exactly
the offline path the gate is supposed to handle.

## Files (5, one commit on `main`)

| file | what |
|---|---|
| `.github/workflows/gate-shot.yml` | the workflow (manual dispatch only) |
| `gate-run.sh` | everything the emulator does, run as `bash gate-run.sh` |
| `gate-assets/update_gate.xml` | the forced cached manifest (minVersion 70, versionCode 69) |
| `gate-assets/setup.xml` | `setup/done = true`, so the first-run screen does not cover the gate |
| `GATE-SHOT-README.md` | this note |

### Why run 2 showed the setup screen

`WebShellActivity.onCreate` starts `SetupActivity` («خلّي التطبيق يشتغل صح») whenever the
`setup` prefs file has no `done = true`, and only the «تمام، ابدأ» button writes that flag.
On a fresh install the setup screen sits on top of the shell, and the gate the shell draws
underneath is never visible. Run 2 wrote `update_gate.xml` but not `setup.xml`.

The fix is a second prefs file, `shared_prefs/setup.xml` with `<boolean name="done" value="true" />`,
pushed with the same owner and SELinux label as the app's own files before the app starts.
Nothing in the app changes.

Run 1 of this workflow failed after 100 seconds with "the process /usr/bin/sh failed with exit code 2"
and produced no files. The step logic now lives in `gate-run.sh` (bash, `set +e`, every command
logged with its exit code into `ci-gate/run.log`), so a failure shows up in the committed
`ci-gate/run.log` instead of only in the job log.

Nothing else in the repo changes. Do not touch `assets/web/`.

## Run

Actions -> **gate-shot** -> Run workflow (branch `main`). About 7-9 minutes.

The job pulls the APK from the live site and refuses to continue if its SHA-256 is not
`daf9c8271fb6a74e98ccbe82ff965fb536b0506bb31859e0125126b80008ac6b`.

## Output

`ci-gate/` (also committed back to the repo, and attached to the run):

- `1-gate.png` + `1-gate.xml` - the gate screen
- `2-update-failed.png` + `2-update-failed.xml` - after pressing the update button with no network
- `3-retry.png` + `3-retry.xml` - after pressing the retry button with no network
- `prefs-on-device.txt` - proof the cached manifest was written on the phone
- `activity.txt`, `logcat.txt`

## What the screenshots have to show

1. Title «لازم تحدّث التطبيق», then «النسخة اللي عندك (1.7.37) أقدم من الحد الأدنى المسموح (1.7.38).»,
   then the notes line, then «حجم التحديث: 7.9 م.ب», then three buttons in order:
   «حدّث دلوقتي», «جرّب تاني», «افتح لينك التنزيل في المتصفح». Arabic joined and right-to-left,
   nothing clipped, nothing overlapping, all inside the screen.
2. A reason line in place of the empty status: «التنزيل فشل — الشبكة قطعت أو السايت مش رادّ. جرّب تاني»
   and the button usable again.
3. «فيه نسخة 1.7.38 — دوس «حدّث دلوقتي»» - the cached manifest is used while offline.

If a tap misses, the matching `.xml` dump still shows what was on screen.
