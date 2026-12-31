import { readFileSync } from "node:fs";
import { after, before, beforeEach, test } from "node:test";
import { assertFails, assertSucceeds, initializeTestEnvironment } from "@firebase/rules-unit-testing";
import {
  collection, doc, getDoc, getDocs, query, serverTimestamp, setDoc, updateDoc, where, writeBatch,
} from "firebase/firestore";

let env;
const CODE = "ABCD2345";
const user = (uid) => env.authenticatedContext(uid, { email: `${uid}@example.com` }).firestore();
const seed = (fn) => env.withSecurityRulesDisabled((c) => fn(c.firestore()));

before(async () => {
  env = await initializeTestEnvironment({
    projectId: "demo-officecam",
    firestore: { rules: readFileSync(new URL("../firestore.rules", import.meta.url), "utf8") },
  });
});
after(() => env.cleanup());
beforeEach(async () => {
  await env.clearFirestore();
  await seed(async (db) => {
    await setDoc(doc(db, "devices/cam"), { ownerUid: "owner", name: "Lobby", streaming: true, facing: "back" });
    await setDoc(doc(db, `pairingCodes/${CODE}`), {
      deviceId: "cam", deviceName: "Lobby", ownerUid: "owner", claimedBy: null,
      expiresAt: new Date(Date.now() + 600000),
    });
    await setDoc(doc(db, "devices/cam/viewers/friend"), { viewerUid: "friend", status: "approved" });
  });
});

function pair(uid, extra = {}) {
  const db = user(uid);
  const batch = writeBatch(db);
  batch.update(doc(db, `pairingCodes/${CODE}`), { claimedBy: uid });
  batch.set(doc(db, `devices/cam/viewers/${uid}`), {
    viewerUid: uid, viewerEmail: `${uid}@example.com`, status: "pending",
    pairingCode: CODE, createdAt: serverTimestamp(), ...extra,
  });
  return batch.commit();
}
const session = (uid) => ({ viewerUid: uid, offer: "v=0", status: "requested", createdAt: serverTimestamp() });

test("signed-out users get nothing", async () => {
  const db = env.unauthenticatedContext().firestore();
  await assertFails(getDoc(doc(db, "devices/cam")));
  await assertFails(getDoc(doc(db, `pairingCodes/${CODE}`)));
});

test("strangers cannot read the device or open a session", async () => {
  const db = user("stranger");
  await assertFails(getDoc(doc(db, "devices/cam")));
  await assertFails(setDoc(doc(db, "devices/cam/sessions/s"), session("stranger")));
});

test("codes cannot be listed", async () => {
  await assertFails(getDocs(collection(user("stranger"), "pairingCodes")));
});

test("pairing creates a pending viewer with no access until approved", async () => {
  await assertSucceeds(pair("viewer"));
  const db = user("viewer");
  await assertFails(getDoc(doc(db, "devices/cam")));
  await assertFails(setDoc(doc(db, "devices/cam/sessions/s"), session("viewer")));
  await assertFails(updateDoc(doc(db, "devices/cam/viewers/viewer"), { status: "approved" }));
  await assertSucceeds(updateDoc(doc(user("owner"), "devices/cam/viewers/viewer"), { status: "approved" }));
  await assertSucceeds(getDoc(doc(db, "devices/cam")));
  await assertSucceeds(setDoc(doc(db, "devices/cam/sessions/s"), session("viewer")));
});

test("a viewer cannot self-approve while pairing", async () => {
  await assertFails(pair("viewer", { status: "approved" }));
});

test("a code works once", async () => {
  await assertSucceeds(pair("viewer"));
  await assertFails(pair("second"));
});

test("an expired code is rejected", async () => {
  await seed((db) => updateDoc(doc(db, `pairingCodes/${CODE}`), { expiresAt: new Date(Date.now() - 1000) }));
  await assertFails(pair("viewer"));
});

test("a viewer record cannot be created without claiming a code", async () => {
  await assertFails(setDoc(doc(user("viewer"), "devices/cam/viewers/viewer"), {
    viewerUid: "viewer", viewerEmail: "viewer@example.com", status: "pending",
    pairingCode: CODE, createdAt: serverTimestamp(),
  }));
});

test("only the owner sees the push token and lists sessions", async () => {
  await assertSucceeds(setDoc(doc(user("owner"), "devices/cam/private/push"), { token: "t" }));
  await assertFails(getDoc(doc(user("friend"), "devices/cam/private/push")));
  const q = (uid) => getDocs(query(collection(user(uid), "devices/cam/sessions"), where("status", "==", "requested")));
  await assertSucceeds(q("owner"));
  await assertFails(q("friend"));
});

test("signalling is private to the owner and the session's viewer", async () => {
  await assertSucceeds(setDoc(doc(user("friend"), "devices/cam/sessions/s"), session("friend")));
  await assertSucceeds(setDoc(doc(user("friend"), "devices/cam/sessions/s/offerCandidates/c"), { candidate: "x" }));
  await assertFails(setDoc(doc(user("friend"), "devices/cam/sessions/s/answerCandidates/c"), { candidate: "x" }));
  await assertSucceeds(updateDoc(doc(user("owner"), "devices/cam/sessions/s"), { answer: "v=0", status: "answered" }));
  await assertSucceeds(updateDoc(doc(user("friend"), "devices/cam/sessions/s"), { requestedFacing: "front:1" }));
  await assertSucceeds(updateDoc(doc(user("friend"), "devices/cam/sessions/s"), { status: "ended" }));
  await seed((db) => setDoc(doc(db, "devices/cam/viewers/other"), { viewerUid: "other", status: "approved" }));
  await assertFails(getDoc(doc(user("other"), "devices/cam/sessions/s")));
  await assertFails(getDoc(doc(user("other"), "devices/cam/sessions/s/offerCandidates/c")));
});

test("viewers cannot change the device record", async () => {
  await assertFails(updateDoc(doc(user("friend"), "devices/cam"), { streaming: false }));
  await assertFails(updateDoc(doc(user("owner"), "devices/cam"), { ownerUid: "friend" }));
});
