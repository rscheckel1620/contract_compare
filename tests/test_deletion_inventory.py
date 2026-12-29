"""Recovery inventory validation must fail closed before starting a restore."""
import copy
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / 'ops'))
from deletions import validate


class InventoryValidation(unittest.TestCase):
    def setUp(self):
        self.manifest = dict(schema=1, project='source', createdAt='2026-01-01T00:00:00+00:00')
        self.ledger = dict(schema=1, sourceProject='source', exportedAt='2026-01-02T00:00:00+00:00',
                           anchorUserId='e6048889-3db4-4c09-b89d-2ff3a5590593',
                           tasks=[dict(id='be227c28-ff5f-40d6-be01-5ef47558eefe',
                                       ownerId='e6048889-3db4-4c09-b89d-2ff3a5590593')], files=[])

    def test_valid_and_empty_inventories(self):
        validate(self.ledger, self.manifest, 'restore')
        self.ledger['tasks'] = []
        validate(self.ledger, self.manifest, 'restore')

    def test_rejects_wrong_source_and_same_target(self):
        with self.assertRaises(ValueError):
            validate(self.ledger, self.manifest, 'source')
        self.ledger['sourceProject'] = 'unrelated'
        with self.assertRaises(ValueError):
            validate(self.ledger, self.manifest, 'restore')

    def test_rejects_stale_future_and_ambiguous_time(self):
        for when in ('2025-12-31T00:00:00+00:00', '2999-01-01T00:00:00+00:00', '2026-01-02T00:00:00'):
            with self.subTest(when=when), self.assertRaises(ValueError):
                self.ledger['exportedAt'] = when
                validate(self.ledger, self.manifest, 'restore')

    def test_rejects_duplicate_and_malformed_ids(self):
        self.ledger['tasks'].append(copy.deepcopy(self.ledger['tasks'][0]))
        with self.assertRaises(ValueError):
            validate(self.ledger, self.manifest, 'restore')
        self.ledger['tasks'].pop()
        self.ledger['tasks'][0]['ownerId'] = '../../other'
        with self.assertRaises(ValueError):
            validate(self.ledger, self.manifest, 'restore')


if __name__ == '__main__':
    unittest.main()
