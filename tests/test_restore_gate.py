"""An unsuccessful deletion replay must never produce a service start command."""
import hashlib
import json
import pathlib
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / 'ops'))
import restore


class RestoreReadGate(unittest.TestCase):
    def test_failed_replay_leaves_application_stopped(self):
        workspace_temp = pathlib.Path(tempfile.gettempdir()).resolve()
        with tempfile.TemporaryDirectory(prefix='restore-gate-') as directory:
            root = pathlib.Path(directory).resolve()
            self.assertTrue(root.is_relative_to(workspace_temp.resolve()))
            backup = root / 'backup'
            backup.mkdir()
            (backup / 'deployment.env').write_text('HTTP_PORT=18120\n')
            for kind in restore.VOLUMES:
                with tarfile.open(backup / (kind + '.tgz'), 'w:gz'):
                    pass
            manifest = dict(schema=1, project='source', createdAt='2026-01-01T00:00:00+00:00', images={},
                            files={p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in backup.iterdir()})
            (backup / 'manifest.json').write_text(json.dumps(manifest))
            ledger = root / 'deletions.json'
            ledger.write_text(json.dumps(dict(schema=1, sourceProject='source',
                                              exportedAt='2026-01-02T00:00:00+00:00',
                                              anchorUserId='e6048889-3db4-4c09-b89d-2ff3a5590593', tasks=[], files=[])))
            commands = []

            def run(command, capture=False):
                commands.append(command)
                if command[:3] == ['docker', 'volume', 'ls']:
                    return ''
                if 'ps' in command:
                    return 'mysql\n'
                if command[-1] == 'deletion-replay':
                    raise RuntimeError('Simulated transactional replay rejection')
                return '' if capture else None

            argv = ['restore.py', str(backup), '--project', 'isolated', '--deletions', str(ledger)]
            with patch.object(restore, 'ROOT', root), patch.object(restore, 'run', run), patch.object(sys, 'argv', argv):
                with self.assertRaisesRegex(RuntimeError, 'replay rejection'):
                    restore.main()
            self.assertFalse((root / '.local/restores/isolated/start-command.json').exists())
            starts = [command for command in commands if command[:2] == ['docker', 'compose'] and 'up' in command]
            self.assertEqual(len(starts), 1)
            self.assertEqual(starts[0][-1], 'mysql')


if __name__ == '__main__':
    unittest.main()
