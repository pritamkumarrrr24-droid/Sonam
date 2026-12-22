const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";
const EVE_UID = "eve_uid_003";
const ALICE_CODE = "SC-ALICE1";
const BOB_CODE = "SC-BOB222";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(msAgo = 2000) {
  return new Date(Date.now() - msAgo);
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Unauthenticated users cannot read or write any collection", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection("users").doc(ALICE_UID).get());
  await assertFails(db.collection("directory").doc(ALICE_CODE).get());
  await assertFails(db.collection("sessions").get());
  await assertFails(
    db.collection("sessions").doc("sess_1").set({
      hostUid: BOB_UID,
      viewerUid: ALICE_UID,
      initiatorUid: ALICE_UID,
      participantUids: [BOB_UID, ALICE_UID],
      hostShareCode: BOB_CODE,
      hostName: "Bob",
      viewerShareCode: ALICE_CODE,
      viewerName: "Alice",
      direction: "VIEW_REQUEST",
      status: "pending",
      audioEnabled: false,
      createdAt: pastDate(),
      updatedAt: pastDate(),
    })
  );
});

test("User profiles enforce owner-only PII isolation and immutable shareCode/createdAt", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(10000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      shareCode: ALICE_CODE,
      displayName: "Alice",
      email: "alice@example.com",
      allowIncomingRequests: true,
      requireAudioConsent: true,
      frontCameraDefault: true,
      showSessionIndicatorBanner: true,
      autoEndMinutes: 30,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Bob cannot read or mutate Alice's private profile
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({ displayName: "Hacked" })
  );

  // Alice can update privacy settings
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      allowIncomingRequests: false,
      autoEndMinutes: 15,
      updatedAt: pastDate(1000),
    })
  );

  // Alice cannot mutate shareCode or inject unknown field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      shareCode: "SC-NEW999",
      updatedAt: pastDate(500),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: pastDate(500),
    })
  );

  // Future timestamp rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      allowIncomingRequests: true,
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

test("Directory permits single-doc lookup by code but blocks list scraping and spoofing", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = pastDate(5000);

  await assertSucceeds(
    aliceDb.collection("directory").doc(ALICE_CODE).set({
      userId: ALICE_UID,
      shareCode: ALICE_CODE,
      displayName: "Alice",
      acceptingRequests: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob can look up a known code
  await assertSucceeds(bobDb.collection("directory").doc(ALICE_CODE).get());
  // Scraping entire directory is blocked
  await assertFails(bobDb.collection("directory").get());
  // Bob cannot overwrite Alice's code
  await assertFails(
    bobDb.collection("directory").doc(ALICE_CODE).update({
      displayName: "Spoofed",
      updatedAt: pastDate(1000),
    })
  );
});

test("Camera sessions require pending start, explicit host consent, and block third parties", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const created = pastDate(10000);

  // Alice (viewer) cannot forge an already-approved session for Bob's camera
  await assertFails(
    aliceDb.collection("sessions").doc("sess_forged").set({
      hostUid: BOB_UID,
      viewerUid: ALICE_UID,
      initiatorUid: ALICE_UID,
      participantUids: [BOB_UID, ALICE_UID],
      hostShareCode: BOB_CODE,
      hostName: "Bob",
      viewerShareCode: ALICE_CODE,
      viewerName: "Alice",
      direction: "VIEW_REQUEST",
      status: "approved",
      audioEnabled: false,
      consentTimestamp: created,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid pending request created by Alice to view Bob's camera
  await assertSucceeds(
    aliceDb.collection("sessions").doc("sess_ok").set({
      hostUid: BOB_UID,
      viewerUid: ALICE_UID,
      initiatorUid: ALICE_UID,
      participantUids: [BOB_UID, ALICE_UID],
      hostShareCode: BOB_CODE,
      hostName: "Bob",
      viewerShareCode: ALICE_CODE,
      viewerName: "Alice",
      direction: "VIEW_REQUEST",
      note: "Checking front gate",
      status: "pending",
      audioEnabled: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Unfiltered list query denied; participant-scoped query succeeds
  await assertFails(aliceDb.collection("sessions").get());
  await assertSucceeds(
    aliceDb.collection("sessions").where("participantUids", "array-contains", ALICE_UID).get()
  );

  // Eve cannot read or list Alice/Bob's session
  await assertFails(eveDb.collection("sessions").doc("sess_ok").get());

  // Alice (viewer) cannot self-approve Bob's camera
  await assertFails(
    aliceDb.collection("sessions").doc("sess_ok").update({
      status: "approved",
      audioEnabled: false,
      consentTimestamp: pastDate(2000),
      updatedAt: pastDate(2000),
    })
  );

  // ICE candidates are blocked BEFORE approval
  await assertFails(
    bobDb.collection("sessions").doc("sess_ok").collection("candidates").doc("c1").set({
      senderUid: BOB_UID,
      role: "host",
      participantUids: [BOB_UID, ALICE_UID],
      sdpMid: "0",
      sdpMLineIndex: 0,
      candidate: "candidate:123 1 udp 2122260223 192.168.1.2 50000 typ host",
      createdAt: pastDate(1000),
    })
  );

  // Bob (host) explicitly approves with consentTimestamp
  await assertSucceeds(
    bobDb.collection("sessions").doc("sess_ok").update({
      status: "approved",
      audioEnabled: true,
      consentTimestamp: pastDate(3000),
      updatedAt: pastDate(3000),
    })
  );

  // Now Bob posts SDP offer and marks active
  await assertSucceeds(
    bobDb.collection("sessions").doc("sess_ok").update({
      offerSdp: "v=0\r\no=- 12345 2 IN IP4 127.0.0.1\r\n",
      status: "active",
      updatedAt: pastDate(2000),
    })
  );

  // Alice posts SDP answer
  await assertSucceeds(
    aliceDb.collection("sessions").doc("sess_ok").update({
      answerSdp: "v=0\r\no=- 67890 2 IN IP4 127.0.0.1\r\n",
      updatedAt: pastDate(1500),
    })
  );

  // Approved participants can exchange ICE candidates; Eve cannot
  await assertSucceeds(
    bobDb.collection("sessions").doc("sess_ok").collection("candidates").doc("c1").set({
      senderUid: BOB_UID,
      role: "host",
      participantUids: [BOB_UID, ALICE_UID],
      sdpMid: "0",
      sdpMLineIndex: 0,
      candidate: "candidate:123 1 udp 2122260223 192.168.1.2 50000 typ host",
      createdAt: pastDate(1000),
    })
  );
  await assertFails(
    eveDb.collection("sessions").doc("sess_ok").collection("candidates").doc("c_eve").set({
      senderUid: EVE_UID,
      role: "viewer",
      participantUids: [BOB_UID, ALICE_UID],
      sdpMid: "0",
      sdpMLineIndex: 0,
      candidate: "candidate:evil",
      createdAt: pastDate(1000),
    })
  );
  await assertSucceeds(
    aliceDb
      .collection("sessions")
      .doc("sess_ok")
      .collection("candidates")
      .where("participantUids", "array-contains", ALICE_UID)
      .get()
  );

  // Bob revokes / ends immediately; terminal lock blocks reopening
  await assertSucceeds(
    bobDb.collection("sessions").doc("sess_ok").update({
      status: "ended",
      updatedAt: pastDate(500),
    })
  );
  await assertFails(
    bobDb.collection("sessions").doc("sess_ok").update({
      status: "active",
      updatedAt: pastDate(200),
    })
  );
  await assertFails(
    aliceDb.collection("sessions").doc("sess_ok").update({
      answerSdp: "v=0\r\ntampered",
      updatedAt: pastDate(100),
    })
  );
});
