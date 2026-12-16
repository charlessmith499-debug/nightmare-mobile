#!/usr/bin/env python3
"""Fail-closed pre-package evidence gate. Does not run a model or replay itself."""
import argparse
import json
import re
import sys
from pathlib import Path

BASELINE = 'cac115dedaf0471c7f44e18c76ca73b8dc1a9b2f'
# From the physical-device reports, not inferred per-frame detector inputs.
BASELINE_ATTEMPTS = {
    '698-first': {'samples': 11, 'bodyMissing': 6, 'edge': 11, 'longestMissing': 6,
                  'endpoint': 'RISK', 'fullBodyMissing': 6, 'fullBodyUnsafe': 0,
                  'safeBottom': 5, 'corroboratedPairs': 0},
    '698-retry': {'samples': 11, 'bodyMissing': 6, 'edge': 11, 'longestMissing': 6,
                  'endpoint': 'RISK', 'fullBodyMissing': 6, 'fullBodyUnsafe': 1,
                  'safeBottom': 4, 'corroboratedPairs': 0},
}
CASES = {'visible_pair': ('reject', 'accept'), 'true_drift': ('reject', 'reject'),
         'directed_closeup': (None, 'accept'), 'lost_endpoint': (None, 'reject')}


def check(report, candidate):
    errors = []
    def need(ok, message):
        if not ok:
            errors.append(message)
    need(bool(re.fullmatch(r'[0-9a-f]{40}', candidate)) and candidate != BASELINE,
         'candidate must be a distinct full source commit SHA')
    need(report.get('baseline_commit') == BASELINE, 'baseline source mismatch')
    need(report.get('candidate_commit') == candidate, 'candidate source mismatch')
    need(report.get('baseline_attempts') == BASELINE_ATTEMPTS, 'device baseline metrics missing or altered')
    cases = report.get('cases')
    if not isinstance(cases, dict):
        cases = {}
    for name, (old, new) in CASES.items():
        case = cases.get(name, {})
        if not isinstance(case, dict):
            case = {}
        need(case.get('evidence_kind') == 'real_labeled_frames', f'{name}: real labeled frames required')
        digest = case.get('evidence_sha256', '')
        need(isinstance(digest, str) and bool(re.fullmatch(r'[0-9a-f]{64}', digest)), f'{name}: fixture digest required')
        need(case.get('same_input') is True, f'{name}: same replay input required')
        need(bool(case.get('replay_log')), f'{name}: replay log reference required')
        if old is not None:
            need(case.get('baseline_result') == old, f'{name}: baseline failure/safety behavior not reproduced')
        need(case.get('candidate_result') == new, f'{name}: candidate must {new}')
        need(case.get('endpoint_verified') is True, f'{name}: endpoint review required')
    for field in ('focused_tests_passed', 'staged_integration_passed', 'android_compile_passed', 'retry_inputs_verified'):
        need(report.get(field) is True, f'{field}: not established')
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', required=True)
    parser.add_argument('--report', required=True, type=Path)
    args = parser.parse_args()
    try:
        report = json.loads(args.report.read_text())
        if not isinstance(report, dict):
            raise ValueError('report must be an object')
    except (OSError, ValueError) as exc:
        print(f'BLOCKED: real replay report unavailable: {exc}', file=sys.stderr)
        return 1
    errors = check(report, args.candidate)
    if errors:
        print('BLOCKED:\n- ' + '\n- '.join(errors), file=sys.stderr)
        return 1
    print('Pre-package evidence manifest checks passed; independently verify replay logs. Physical-device acceptance still required.')
    return 0


if __name__ == '__main__':
    sys.exit(main())
