"""Export tombstones and replay them on an isolated restore before starting the API.

The inventory contains IDs only, never document names, content or credentials.
An operator must retain a current inventory independently of the restored backup.
"""
import argparse
import hashlib
import json
import os
import pathlib
import uuid
from datetime import datetime, timezone


def timestamp(value):
    result = datetime.fromisoformat(value)
    if result.tzinfo is None:
        raise ValueError('Timestamps must include a timezone')
    return result


def validate(ledger, manifest, target_project):
    if ledger.get('schema') != 1 or manifest.get('schema') != 1:
        raise ValueError('Unsupported recovery schema')
    if ledger['sourceProject'] != manifest['project'] or target_project == manifest['project']:
        raise ValueError('Recovery source must match; target must be a different project')
    exported = timestamp(ledger['exportedAt'])
    if exported < timestamp(manifest['createdAt']) or exported > datetime.now(timezone.utc):
        raise ValueError('Deletion inventory must be newer than the backup and not future-dated')
    uuid.UUID(ledger['anchorUserId'])
    for kind in ('tasks', 'files'):
        seen = set()
        for entry in ledger[kind]:
            uuid.UUID(entry['id'])
            uuid.UUID(entry['ownerId'])
            if entry['id'] in seen:
                raise ValueError('Duplicate deletion ID')
            seen.add(entry['id'])


def connect():
    import pymysql
    return pymysql.connect(host=os.environ.get('DB_HOST', 'mysql'),
                           user=os.environ.get('DB_USER', 'contract_compare'),
                           password=os.environ['DB_PASSWORD'],
                           database=os.environ.get('DB_NAME', 'contract_compare'),
                           charset='utf8mb4', cursorclass=pymysql.cursors.DictCursor)


def export(db, project):
    # A repeatable-read snapshot keeps both sets consistent. Its time is taken
    # BEFORE the snapshot: do not claim to cover deletes that arrive afterward.
    exported_at = datetime.now(timezone.utc).isoformat()
    with db.cursor() as cursor:
        cursor.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ')
        cursor.execute('START TRANSACTION WITH CONSISTENT SNAPSHOT')
        cursor.execute('SELECT id FROM app_user ORDER BY created_at,id LIMIT 1')
        anchor = cursor.fetchone()['id']
        result = dict(schema=1, sourceProject=project, exportedAt=exported_at,
                      anchorUserId=anchor)
        for kind, table in (('tasks', 'comparison_task'), ('files', 'stored_file')):
            cursor.execute(f'SELECT id,owner_id AS ownerId FROM {table} WHERE deleted_at IS NOT NULL ORDER BY id')
            result[kind] = cursor.fetchall()
    db.rollback()
    return result


def replay(db, ledger, manifest, target_project):
    validate(ledger, manifest, target_project)
    counts = dict(tasks=0, files=0, absentTasks=0, absentFiles=0)
    try:
        with db.cursor() as cursor:
            cursor.execute('SELECT id FROM app_user ORDER BY created_at,id LIMIT 1')
            if cursor.fetchone()['id'] != ledger['anchorUserId']:
                raise ValueError('Inventory belongs to a different installation')
            # Preflight every owner before mutating anything; rollback also
            # protects against an error encountered later in the transaction.
            rows = {}
            for kind, table in (('tasks', 'comparison_task'), ('files', 'stored_file')):
                rows[kind] = []
                for entry in ledger[kind]:
                    cursor.execute(f'SELECT * FROM {table} WHERE id=%s FOR UPDATE', (entry['id'],))
                    row = cursor.fetchone()
                    if row is None:
                        counts['absent' + kind.title()] += 1
                        continue  # Resources created after the backup are absent.
                    if row['owner_id'] != entry['ownerId']:
                        raise ValueError('Deletion owner does not match restored resource')
                    rows[kind].append(row)

            def enqueue(kind, resource, prefix):
                cursor.execute("""INSERT INTO cleanup_job(id,kind,resource_id,object_prefix,available_at)
                    VALUES(%s,%s,%s,%s,CURRENT_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE
                    status='QUEUED',available_at=CURRENT_TIMESTAMP(6),claim_token=NULL,
                    lease_until=NULL,completed_at=NULL""", (str(uuid.uuid4()), kind, resource, prefix))

            for row in rows['tasks']:
                cursor.execute("""UPDATE comparison_task SET deleted_at=COALESCE(deleted_at,CURRENT_TIMESTAMP(6)),
                    lifecycle='DELETING',name='',error_message=NULL,attempt_token=attempt_token+1,
                    status=IF(status IN ('QUEUED','RUNNING','CANCEL_REQUESTED'),'CANCELED',status),
                    lease_until=NULL WHERE id=%s""", (row['id'],))
                cursor.execute("UPDATE report SET status='DELETED',claim_token=NULL,lease_until=NULL WHERE task_id=%s", (row['id'],))
                enqueue('TASK', row['id'], 'subjects/' + row['owner_id'] + '/tasks/' + row['id'] + '/')
                counts['tasks'] += 1
            for row in rows['files']:
                cursor.execute("""SELECT COUNT(*) AS n FROM comparison_task WHERE deleted_at IS NULL
                    AND (left_file_id=%s OR right_file_id=%s)""", (row['id'], row['id']))
                if cursor.fetchone()['n']:
                    raise ValueError('Inventory is incomplete: a deleted file has an active task')
                cursor.execute("""UPDATE stored_file SET deleted_at=COALESCE(deleted_at,CURRENT_TIMESTAMP(6)),
                    filename='',scan_status='DELETED' WHERE id=%s""", (row['id'],))
                enqueue('FILE', row['id'], row['object_key'])
                counts['files'] += 1
            cursor.execute("INSERT INTO audit_event(action,target_id) VALUES('RESTORE_DELETIONS_REPLAY',%s)", (target_project,))
        db.commit()
    except BaseException:
        db.rollback()
        raise
    return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('export', 'replay'))
    parser.add_argument('--ledger', type=pathlib.Path, default=pathlib.Path('/recovery/deletions.json'))
    parser.add_argument('--manifest', type=pathlib.Path, default=pathlib.Path('/recovery/manifest.json'))
    parser.add_argument('--source-project', default=os.environ.get('RESTORE_SOURCE_PROJECT', 'contract-compare'))
    parser.add_argument('--target-project', default=os.environ.get('RESTORE_TARGET_PROJECT'))
    parser.add_argument('--proof', type=pathlib.Path, default=pathlib.Path('/recovery/replay-proof.json'))
    args = parser.parse_args()
    if args.action == 'replay' and (not args.target_project or os.environ.get('RESTORE_DATABASE_ONLY') != 'true'):
        parser.error('Replay requires an isolated database-only target; use ops/restore.py')
    with connect() as db:
        if args.action == 'export':
            data = export(db, args.source_project)
            args.ledger.parent.mkdir(parents=True, exist_ok=True)
            temp = args.ledger.with_suffix('.tmp')
            temp.write_text(json.dumps(data, indent=2), encoding='utf-8')
            temp.replace(args.ledger)
            print(json.dumps(dict(exportedAt=data['exportedAt'], tasks=len(data['tasks']), files=len(data['files']))))
        else:
            ledger_bytes = args.ledger.read_bytes()
            manifest_bytes = args.manifest.read_bytes()
            counts = replay(db, json.loads(ledger_bytes), json.loads(manifest_bytes), args.target_project)
            proof = dict(status='SUCCEEDED', targetProject=args.target_project,
                         ledgerSha256=hashlib.sha256(ledger_bytes).hexdigest(),
                         manifestSha256=hashlib.sha256(manifest_bytes).hexdigest(), counts=counts)
            args.proof.write_text(json.dumps(proof, indent=2), encoding='utf-8')
            print(json.dumps(proof))


if __name__ == '__main__':
    main()
