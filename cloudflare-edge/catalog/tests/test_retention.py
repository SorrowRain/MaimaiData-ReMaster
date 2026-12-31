"""Exercise recovery maintenance independently of the scheduled publisher."""

from datetime import UTC, datetime

import pytest

from starfold_catalog import history, publish, retention
from starfold_catalog.objects import OBJECTS, as_json
from starfold_catalog.storage import PRIVATE, PUBLIC
from test_publish import signed_world as signed_world
from test_publish import world as world


def _timestamps(w, monkeypatch, when):
    paginate = w.r2.client.paginate

    def pages(Bucket, Prefix):
        for page in paginate(Bucket, Prefix):
            for obj in page["Contents"]:
                obj["LastModified"] = datetime.fromtimestamp(when, UTC)
            yield page

    monkeypatch.setattr(w.r2.client, "paginate", pages)


def _change(w, value):
    (w.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": [value]}]}))


def test_budget_failure_does_not_lock_out_collection_after_a_week(world, monkeypatch):
    world.run(bootstrap=True)
    head = world.head()
    client = world.r2.client
    unused = PUBLIC, OBJECTS + "b" * 64 + ".json"
    client.files[unused] = b"x" * 256_000, "unused"
    _timestamps(world, monkeypatch, head.version - retention.GRACE - 1)
    monkeypatch.setattr(client, "delete_object", lambda Bucket, Key: client.files.pop((Bucket, Key)))
    limit = sum(len(v[0]) for v in client.files.values()) + publish.MAX_RELEASE_GROWTH - 1
    monkeypatch.setattr(publish, "BUDGET", limit)
    _change(world, "new")
    with pytest.raises(ValueError, match="Storage budget"):
        world.run()
    world.now += 8 * 86400
    public = world.key.public_key()
    assert retention.prune(world.r2, public)["eligibleBytes"] == 256_000
    assert unused in client.files
    assert retention.prune(world.r2, public, apply=True)["deleted"] == 1
    assert unused not in client.files
    assert world.run()["action"] == "published"
    assert world.head().version > head.version


def test_stale_head_does_not_move_watermark_or_delete_past_a_newer_record(world, monkeypatch):
    world.run(bootstrap=True)
    head = world.head()
    client = world.r2.client
    _timestamps(world, monkeypatch, head.version - retention.GRACE + 1)
    world.now += 30 * 86400
    client.files[PUBLIC, OBJECTS + "b" * 64 + ".json"] = b"x", "new"
    assert retention.prune(world.r2, world.key.public_key())["eligible"] == 0
    client.files[PRIVATE, publish.record_path(head.version + 1)] = b"candidate", "newer"
    before = dict(client.files)
    with pytest.raises(ValueError, match="newer journal"):
        retention.prune(world.r2, world.key.public_key(), apply=True)
    assert client.files == before


@pytest.mark.parametrize("gap_days", [0, 21])
def test_gc_retries_lost_post_commit_cleanup_and_never_deletes_a_sealed_shard(world, monkeypatch, gap_days):
    client = world.r2.client
    public = world.key.public_key()
    checkpoints = []
    unknown = PRIVATE, publish._history_key(world.now - 1)
    with monkeypatch.context() as patch:
        patch.setattr(publish, "_cleanup_history", lambda *_: None)
        update = history.update

        def shard_boundary(*args, **kwargs):
            return {**update(*args, **kwargs), "archiveSoon": int(not checkpoints)}

        patch.setattr(history, "update", shard_boundary)
        for index in range(6):
            world.now += gap_days * 86400
            _change(world, str(index))
            result = world.run(bootstrap=index == 0)
            checkpoints.append((PRIVATE, publish._history_key(result["version"])))
    assert all(key in client.files for key in checkpoints)
    # Hold public file ages fixed to exercise only private checkpoint cleanup.
    _timestamps(world, monkeypatch, world.now)
    if not gap_days:
        assert retention.prune(world.r2, public)["eligible"] == 0
    # An old file without a signed classification must survive.
    client.files[unknown] = (b"orphan outside ancestry", "unknown")
    world.now += 2 * 86400
    before = set(client.files)
    assert retention.prune(world.r2, public, apply=True)["deleted"] == 3
    assert set(client.files) == before - set(checkpoints[1:-2])
    assert retention.prune(world.r2, public)["eligible"] == 0
