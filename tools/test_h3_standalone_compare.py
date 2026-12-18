import unittest
from unittest.mock import patch
from h3_standalone_compare import compare, counters


class StandaloneTest(unittest.TestCase):
    def test_overlap_and_missing(self):
        self.assertEqual({}, counters(''))
        self.assertEqual({'compute_us':90,'preload_us':75,'graph_total_ms':0.1,'thermal_wait_us':50},
                         counters('H3PERF compute_us=90 preload_us=75\nStudio graph timing x: total_ms=0.1\n'
                                  'H3PERF thermal_wait_us=20\nH3PERF thermal_wait_us=30'))

    def test_match(self):
        a = dict(package=698, inputs_sha256='a'*64, phone='test', steps=4, wall_ms=100,
                 standalone=True, completed=True, start_c=37, log='/dev/null', video='fixture')
        b = dict(a, package=699, wall_ms=60)
        for change in [dict(steps=3),dict(start_c=39),dict(standalone=False),dict(completed=False),
                       dict(inputs_sha256='f'*64),dict(phone='other')]:
            with self.assertRaises(ValueError):
                compare(a,dict(b,**change))
        with patch('h3_standalone_compare.media',side_effect=[([],dict(v='1',a='2')),([],dict(v='2',a='2'))]):
            report=compare(a,b)
            self.assertTrue(report['review_required'])
            self.assertEqual(40,report['wall_reduction_percent'])
