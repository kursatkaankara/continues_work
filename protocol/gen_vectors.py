#!/usr/bin/env python3
"""Generates protocol/test-vectors.json.

Both the Kotlin (android/core) and the Swift (mac/SyncCore) test suites read
this file, so the two implementations are checked against the same expected
values: key/topic derivation, AES-256-GCM envelope, pairing-code rules and
YouTube link parsing.

Requires: pip install cryptography
"""
import base64
import hashlib
import json
import os

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

HERE = os.path.dirname(os.path.abspath(__file__))

CODE = "ABCDE23456FGHJK789MN"
key = hashlib.sha256(("cwsync-v1-key|" + CODE).encode()).digest()
topic = hashlib.sha256(("cwsync-v1-topic|" + CODE).encode()).hexdigest()[:32]
nonce = bytes(range(12))
plaintext = '{"v":1,"rev":7,"origin":"dev-a"}'
sealed = b"\x01" + nonce + AESGCM(key).encrypt(nonce, plaintext.encode(), None)

state_doc = {
    "v": 1,
    "rev": 42,
    "origin": "mac-1234",
    "session": {
        "id": "8f0e7c1a-1111-4222-8333-944455556666",
        "kind": "playlist",
        "title": "Swift dersleri",
        "playlistId": "PLabcdefghij12",
        "items": ["dQw4w9WgXcQ", "abcdefghijk", "ABCDEFGHIJK"],
        "watched": [0],
        "status": "active",
        "createdAt": 1765500000000,
    },
    "playback": {
        "index": 1,
        "position": 123.5,
        "duration": 600,
        "playing": True,
        "rate": 1.25,
        "at": 1765500123000,
        "device": "mac-1234",
        "deviceName": "MacBook",
    },
    "futureField": {"ignored": True},
}

urls = [
    {"in": "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "video": "dQw4w9WgXcQ"},
    {"in": "https://youtu.be/dQw4w9WgXcQ?t=42", "video": "dQw4w9WgXcQ", "start": 42},
    {"in": "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1m30s", "video": "dQw4w9WgXcQ", "start": 90},
    {"in": "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1h2m3s", "video": "dQw4w9WgXcQ", "start": 3723},
    {"in": "https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=PLabcdefghij12&index=4",
     "video": "dQw4w9WgXcQ", "playlist": "PLabcdefghij12", "index": 4},
    {"in": "https://www.youtube.com/playlist?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG",
     "playlist": "PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG"},
    {"in": "https://youtube.com/playlist?list=OLAK5uy_kxyz12345&si=AbCdEf", "playlist": "OLAK5uy_kxyz12345"},
    {"in": "https://www.youtube.com/shorts/abcdefghijk", "video": "abcdefghijk"},
    {"in": "https://www.youtube.com/live/abcdefghijk?si=xyz", "video": "abcdefghijk"},
    {"in": "https://www.youtube.com/embed/abcdefghijk?start=10", "video": "abcdefghijk", "start": 10},
    {"in": "https://music.youtube.com/watch?v=abcdefghijk&feature=share", "video": "abcdefghijk"},
    {"in": "https://www.youtube.com/watch?app=desktop&v=abc-_fghijk&feature=share", "video": "abc-_fghijk"},
    {"in": "youtube.com/watch?v=abcdefghijk", "video": "abcdefghijk"},
    {"in": "  https://youtu.be/abcdefghijk  ", "video": "abcdefghijk"},
    {"in": "Bak şunu izle: https://youtu.be/abcdefghijk?si=q1w2e3 (çok iyi)", "video": "abcdefghijk"},
    {"in": "HTTPS://WWW.YOUTUBE.COM/watch?v=abcdefghijk", "video": "abcdefghijk"},
    {"in": "abcdefghijk", "video": "abcdefghijk"},
    {"in": "PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG", "playlist": "PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG"},
    {"in": "https://example.com/watch?v=abcdefghijk"},
    {"in": "https://www.youtube.com/watch?v=short"},
    {"in": "https://www.youtube.com/@somechannel"},
    {"in": "merhaba"},
    {"in": ""},
]

vectors = {
    "crypto": {
        "code": CODE,
        "codeInputs": ["abcde-23456-fghjk-789mn", " ABCDE 23456 FGHJK 789MN ", "ABCDE23456FGHJK789MN"],
        "invalidCodes": ["ABCDE23456FGHJK789M", "ABCDE23456FGHJK789M0", "ABCDE23456FGHJK789MNP", "ABCDE23456FGHJK789MI", ""],
        "formatted": "ABCDE-23456-FGHJK-789MN",
        "keyHex": key.hex(),
        "topicId": topic,
        "nonceHex": nonce.hex(),
        "plaintext": plaintext,
        "sealedBase64": base64.b64encode(sealed).decode(),
    },
    "stateDoc": json.dumps(state_doc, ensure_ascii=False),
    "urls": urls,
}

with open(os.path.join(HERE, "test-vectors.json"), "w", encoding="utf-8") as f:
    json.dump(vectors, f, ensure_ascii=False, indent=2)
    f.write("\n")
print("wrote test-vectors.json")
