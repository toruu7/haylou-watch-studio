"""Executes the --workout-analytics bytecode on fake workouts (no Haylou Fun APK needed)."""
from __future__ import annotations

import math
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
for _p in (HERE, os.path.join(HERE, "..", "scripts")):
    if _p not in sys.path:
        sys.path.insert(0, _p)

import dalvik_sim
import patch_and_build_apk as pba

RUN, RIDE, WALK, HIKE, SKATE = 1, 2, 9, 126, 60
HAS_PACE_CHART = {RUN, WALK, HIKE}  # stands in for the app's own rule
M_PER_DEG = 111_195.0


class _Refs(dict):
    def __missing__(self, key):
        self[key] = len(self) + 1
        return self[key]


class Workout:
    def __init__(self, kind, points=None, speed=None, pace=None):
        self.kind, self.points, self.speed, self.pace, self.saves = kind, points, speed, pace, 0


def track(legs, step_s=2):
    """legs = [(metres per second, seconds)] -> [(lat, lon, time ms)]"""
    metres, t, pts = 0.0, 0, [(0.0, 0.0, 1_000)]
    for mps, seconds in legs:
        for _ in range(seconds // step_s):
            metres += mps * step_s
            t += step_s
            pts.append((metres / M_PER_DEG, 0.0, 1_000 + t * 1000))
    return pts


def analyse(workout):
    refs = _Refs()
    code = pba._build_workout_analytics_insns(refs, pad_words=1760)
    names = {v: k for k, v in refs.items()}
    days = iter([[workout]])

    def distance(r):
        r[8][0] = dalvik_sim.f2i(math.hypot(r[4] - r[0], r[6] - r[2]) * M_PER_DEG)

    calls = {
        "M_SPORT_BY_DATE": lambda r: next(days, []),
        "M_LIST_SIZE": lambda r: len(r[0]),
        "M_LIST_GET": lambda r: r[0][r[1]],
        "M_SPORT_GET_TYPE": lambda r: r[0].kind,
        "M_SPORT_HAS_ITEM": lambda r: int(r[1] == "F_ITEM_PACE_CHART" and r[0] in HAS_PACE_CHART),
        "M_SPORT_GET_POINTS": lambda r: r[0].points,
        "M_SPORT_GET_SPEEDARR": lambda r: r[0].speed,
        "M_SPORT_SET_SPEEDARR": lambda r: setattr(r[0], "speed", r[1]),
        "M_SPORT_GET_SPACEARR": lambda r: r[0].pace,
        "M_SPORT_SET_SPACEARR": lambda r: setattr(r[0], "pace", r[1]),
        "M_SPORT_UPDATE": lambda r: setattr(r[1], "saves", r[1].saves + 1),
        "M_PT_LAT": lambda r: r[0][0],
        "M_PT_LON": lambda r: r[0][1],
        "M_PT_TIME": lambda r: r[0][2],
        "M_LOC_DIST_BETWEEN": distance,
        # Under 3 minutes, so the Training Effect / VO2 Max stage is skipped
        "M_SPORT_GET_DUR": lambda r: 60,
        "M_SPORT_GET_HRARR": lambda r: None,
        "M_USER_ALL": lambda r: [],
        "M_VO2_DESC": lambda r: [],
        "M_HR_BY_DATE": lambda r: None,
    }
    for name in ("M_SPORT_GET_AVGHR", "M_SPORT_GET_MAXHR", "M_SPORT_GET_MINHR"):
        calls[name] = lambda r: 0
    for name in ("M_SYS_TIME", "M_DATE_GET_TIME", "M_CHINA_TO_LOCAL", "M_UTC_TO_LOCAL"):
        calls[name] = lambda r: 1_700_000_000_000
    for name in ("M_IDATA_Z", "M_APPDB_B", "M_APPDB_SPORT_DAO", "M_APPDB_HR_DAO", "M_APPDB_VO2_DAO", "M_APPDB_USER_DAO"):
        calls[name] = lambda r, n=name: n
    dalvik_sim.run(code, 39, [0], lambda idx, r: calls[names[idx]](r), lambda idx: names[idx])
    return workout


class TestWorkoutSpeedAndPace(unittest.TestCase):
    def test_run_gets_ten_second_speed_and_pace(self):
        w = analyse(Workout(RUN, track([(2.5, 60), (4.0, 60)])))
        self.assertEqual(len(w.speed), 12)
        self.assertEqual(len(w.pace), 12)
        for got, want in zip(w.speed, [900] * 6 + [1440] * 6):  # km/h * 100
            self.assertAlmostEqual(got, want, delta=2)
        for got, want in zip(w.pace, [400] * 6 + [250] * 6):  # seconds per km
            self.assertAlmostEqual(got, want, delta=1)
        self.assertEqual(w.saves, 1)

    def test_second_pass_changes_nothing(self):
        w = analyse(Workout(RUN, track([(3.0, 60)])))
        speed, pace = list(w.speed), list(w.pace)
        analyse(w)
        self.assertEqual((w.speed, w.pace, w.saves), (speed, pace, 1))

    def test_watch_reported_pace_is_kept(self):
        w = analyse(Workout(RUN, track([(3.0, 60)]), pace=[0, 345, 350]))
        self.assertEqual(w.pace, [0, 345, 350])
        self.assertEqual(len(w.speed), 6)

    def test_all_zero_series_count_as_missing(self):
        w = analyse(Workout(RUN, track([(3.0, 60)]), speed=[0, 0], pace=[0, 0, 0]))
        self.assertAlmostEqual(w.speed[0], 1080, delta=2)
        self.assertAlmostEqual(w.pace[0], 333, delta=1)

    def test_pace_comes_from_watch_speed_without_gps(self):
        w = analyse(Workout(RUN, None, speed=[1200, 900]))
        self.assertEqual((w.speed, w.pace), ([1200, 900], [300, 400]))

    def test_all_zero_speed_without_gps_does_not_invent_pace(self):
        w = analyse(Workout(RUN, None, speed=[0, 0, 0]))
        self.assertEqual((w.speed, w.pace, w.saves), ([0, 0, 0], None, 0))

    def test_standing_still_is_slowest_pace(self):
        w = analyse(Workout(RUN, track([(3.0, 20), (0.0, 20), (3.0, 20)])))
        self.assertEqual(w.pace[2:4], [1800, 1800])

    def test_running_rejects_gps_spikes_that_cycling_allows(self):
        run = analyse(Workout(RUN, track([(3.0, 40), (15.0, 2), (3.0, 40)])))
        ride = analyse(Workout(RIDE, track([(3.0, 40), (15.0, 2), (3.0, 40)])))
        self.assertLess(max(run.speed), 1100)
        self.assertGreater(max(ride.speed), 1500)

    def test_ride_gets_speed_but_no_pace(self):
        w = analyse(Workout(RIDE, track([(8.0, 60)])))
        self.assertAlmostEqual(w.speed[0], 2880, delta=3)
        self.assertIsNone(w.pace)

    def test_walks_and_hikes_get_speed_and_pace(self):
        for kind in (WALK, HIKE):
            w = analyse(Workout(kind, track([(1.25, 60)])))
            self.assertEqual((len(w.speed), len(w.pace)), (6, 6))
            self.assertAlmostEqual(w.speed[0], 450, delta=2)
            self.assertAlmostEqual(w.pace[0], 800, delta=3)

    def test_other_gps_sports_get_speed_only(self):
        w = analyse(Workout(SKATE, track([(5.0, 60)])))
        self.assertAlmostEqual(w.speed[0], 1800, delta=2)
        self.assertIsNone(w.pace)

    def test_workouts_without_gps_are_untouched(self):
        for w in (Workout(RUN, None), Workout(WALK, []), Workout(SKATE, None)):
            analyse(w)
            self.assertEqual((w.speed, w.pace, w.saves), (None, None, 0))


if __name__ == "__main__":
    unittest.main()
