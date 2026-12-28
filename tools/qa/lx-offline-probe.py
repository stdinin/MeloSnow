#!/usr/bin/env python3
"""Probe an explicitly supplied LX script with QuickJS and synthetic HTTP callbacks."""
import argparse
import hashlib
import json
from pathlib import Path

import quickjs

MAX_BYTES = 9_000_000
HARNESS = r"""
(() => {
    const pending = new Map();
    let id = 0, requests = 0, inited = null, handler, alerts = 0;
    const names = Object.freeze({ request: 'request', inited: 'inited', updateAlert: 'updateAlert' });
    globalThis.console = Object.freeze({ log() {}, info() {}, warn() {}, error() {}, debug() {} });
    globalThis.setTimeout = (fn, _ms, ...args) => {
        pending.set(++id, () => fn(...args));
        return id;
    };
    globalThis.clearTimeout = key => pending.delete(key);
    globalThis.lx = Object.freeze({
        EVENT_NAMES: names, env: 'mobile', version: '2.0.0',
        currentScriptInfo: {},
        on: async (event, fn) => {
            if (event !== names.request || typeof fn !== 'function') throw Error('invalid listener');
            handler = fn;
        },
        send: async (event, data) => {
            if (event === names.inited && inited === null) inited = data;
            else if (event === names.updateAlert && alerts === 0) alerts++;
            else throw Error('invalid event');
        },
        request: (_address, _options, cb) => {
            requests++;
            const key = ++id;
            pending.set(key, () => cb(Error('QA_OFFLINE'), null, null));
            return () => pending.delete(key);
        },
    });
    return {
        tick() {
            const first = pending.entries().next();
            if (first.done) return false;
            const [key, fn] = first.value;
            pending.delete(key);
            fn();
            return true;
        },
        summary() {
            const actions = new Set(['musicUrl', 'lyric', 'pic']);
            const qualities = new Set(['128k', '320k', 'flac', 'flac24bit']);
            const entries = {};
            for (const name of ['wy', 'tx', 'kw', 'kg', 'mg', 'local']) {
                const value = inited?.sources?.[name];
                if (value?.type !== 'music') continue;
                entries[name] = {
                    actions: Array.isArray(value.actions) ? value.actions.filter(x => actions.has(x)) : [],
                    qualities: Array.isArray(value.qualitys) ? value.qualitys.filter(x => qualities.has(x)) : [],
                };
            }
            return JSON.stringify({ initialized: inited !== null, handler: Boolean(handler),
                declared: entries, mockHttpCallbacks: requests, updateAlerts: alerts });
        },
        dispatch(source) {
            const before = requests;
            const status = { before, outcome: 'pending' };
            Promise.resolve().then(() => handler({
                source, action: 'musicUrl', info: { type: '128k', musicInfo: {
                    songmid: 'qa-fixture', songId: 1, hash: 'qa-fixture',
                    strMediaMid: 'qa-fixture', copyrightId: 'qa-fixture', name: 'QA Fixture',
                    singer: 'QA Artist', albumId: 'qa-fixture', albumAudioId: 1,
                    _types: { '128k': { hash: 'qa-fixture' } },
                } },
            })).then(() => { status.outcome = 'returned'; }, () => { status.outcome = 'rejected'; });
            return () => JSON.stringify({ outcome: status.outcome, mockHttpCallbacks: requests - before });
        },
    };
})()
"""


def drain(context, tick):
    for _ in range(300):
        if not context.execute_pending_job() and not tick():
            return True
    return False


PLATFORMS = {"wy", "tx", "kw", "kg", "mg", "local"}
ACTIONS = {"musicUrl", "lyric", "pic"}
QUALITIES = {"128k", "320k", "flac", "flac24bit"}


def filtered_list(values, allowed):
    return [value for value in values[:16] if isinstance(value, str) and value in allowed]


def count(value):
    return min(10_000, max(0, value)) if type(value) is int else 0


def summary_report(raw):
    declared = {}
    for source, value in raw["declared"].items():
        if source not in PLATFORMS or not isinstance(value, dict):
            continue
        declared[source] = {
            "actions": filtered_list(value["actions"], ACTIONS),
            "qualities": filtered_list(value["qualities"], QUALITIES),
        }
    return {
        "initialized": raw["initialized"] is True,
        "handler": raw["handler"] is True,
        "declared": declared,
        "mockHttpCallbacks": count(raw["mockHttpCallbacks"]),
        "updateAlerts": count(raw["updateAlerts"]),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("script", type=Path)
    args = parser.parse_args()
    with args.script.open("rb") as script:
        body = script.read(MAX_BYTES + 1)
    if len(body) > MAX_BYTES:
        parser.error("script exceeds 9 MB")
    context = quickjs.Context()
    context.set_memory_limit(24 * 1024 * 1024)
    context.set_max_stack_size(512 * 1024)
    context.set_time_limit(0.3)
    # No Python callables, file access, shell, network or credentials are exposed.
    context.eval("const __qa = " + HARNESS)
    tick = context.eval("() => __qa.tick()")
    summary = context.eval("() => __qa.summary()")
    error = None
    actions = {}
    try:
        context.eval(body.decode("utf-8-sig"))
        drained = drain(context, tick)
        result = summary_report(json.loads(summary()))
        if result["handler"]:
            dispatch = context.eval("(source) => __qa.dispatch(source)")
            for source in result["declared"]:
                if "musicUrl" not in result["declared"][source]["actions"]:
                    continue
                read = dispatch(source)
                drain(context, tick)
                value = json.loads(read())
                outcome = value["outcome"]
                actions[source] = {
                    "outcome": outcome if outcome in ("pending", "returned", "rejected") else "unknown",
                    "mockHttpCallbacks": count(value["mockHttpCallbacks"]),
                }
    except (quickjs.JSException, ValueError, TypeError, KeyError, AttributeError) as exc:
        # User script errors may contain arbitrary private strings.
        error = type(exc).__name__
        drained = False
        result = {}
    print(json.dumps({"sha256": hashlib.sha256(body).hexdigest(), "bytes": len(body),
                      "initializationDrained": drained, "evaluationError": error,
                      **result, "syntheticActions": actions}, indent=2))
    return 1 if error else 0


if __name__ == "__main__":
    raise SystemExit(main())
