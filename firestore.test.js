const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_user_123";
const BOB_UID = "bob_user_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function validHistoryPayload(uid, now = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    title: "Ocean Aerial Clip 1080p",
    sourceUrl: "https://example.com/media/ocean.mp4",
    platform: "DIRECT",
    mediaType: "VIDEO",
    qualityLabel: "1080p HD",
    fileSizeBytes: 18432000,
    favorite: false,
    thumbnailUrl: "https://example.com/media/thumb.jpg",
    createdAt: now,
    updatedAt: now,
  };
}

function validBookmarkPayload(uid, now = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    title: "Travel Reel Save",
    url: "https://www.instagram.com/reel/abc123/",
    platform: "INSTAGRAM",
    preferredMediaType: "VIDEO",
    createdAt: now,
    updatedAt: now,
  };
}

function validPreferencesPayload(uid, now = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    defaultQuality: "HD_1080",
    wifiOnly: true,
    themeMode: "DARK",
    createdAt: now,
    updatedAt: now,
  };
}

test("Unauthenticated user cannot read or write history, bookmarks, or preferences", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("history").get());
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("history")
      .doc("rec_1")
      .set(validHistoryPayload(ALICE_UID))
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("bookmarks")
      .doc("bm_1")
      .set(validBookmarkPayload(ALICE_UID))
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("preferences")
      .doc("settings")
      .set(validPreferencesPayload(ALICE_UID))
  );
});

test("Owner can create, list, partially update, and delete cloud download history", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const docRef = aliceDb.collection("users").doc(ALICE_UID).collection("history").doc("rec_001");

  await assertSucceeds(docRef.set(validHistoryPayload(ALICE_UID)));
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("history").get());

  // Partial update: toggle favorite
  await assertSucceeds(
    docRef.update({
      favorite: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field / shadow update
  await assertFails(
    docRef.update({
      favorite: false,
      isPro: true,
      updatedAt: new Date(Date.now() - 300),
    })
  );

  // Reject immutable createdAt modification
  await assertFails(
    docRef.update({
      createdAt: new Date(Date.now() - 300),
      updatedAt: new Date(Date.now() - 300),
    })
  );

  // Reject @DocumentId 'id' inside written payload
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("history")
      .doc("rec_002")
      .set({
        id: "rec_002",
        ...validHistoryPayload(ALICE_UID),
      })
  );

  // Reject tampered future timestamp
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("history")
      .doc("rec_003")
      .set(validHistoryPayload(ALICE_UID, new Date(Date.now() + 60000)))
  );

  await assertSucceeds(docRef.delete());
});

test("Owner can create without optional thumbnailUrl", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const payload = validHistoryPayload(ALICE_UID);
  delete payload.thumbnailUrl;

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("history").doc("rec_no_thumb").set(payload)
  );
});

test("Cross-user isolation blocks Bob from reading or modifying Alice's data", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ALICE_UID).collection("history").doc("rec_1").set(validHistoryPayload(ALICE_UID));
    await db.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_1").set(validBookmarkPayload(ALICE_UID));
    await db.collection("users").doc(ALICE_UID).collection("preferences").doc("settings").set(validPreferencesPayload(ALICE_UID));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("history").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("history").doc("rec_1").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("history").doc("rec_1").update({
      favorite: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_1").delete());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("settings").get());
});

test("Bookmarks CRUD and schema bounds work as expected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bmRef = aliceDb.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_1");

  await assertSucceeds(bmRef.set(validBookmarkPayload(ALICE_UID)));
  await assertSucceeds(
    bmRef.update({
      title: "Updated Reel Name",
      preferredMediaType: "AUDIO",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bmRef.update({
      url: "https://evil.example.com",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(bmRef.delete());
});

test("Preferences enforce fixed document id 'settings' and valid enum values", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const prefRef = aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("settings");

  await assertSucceeds(prefRef.set(validPreferencesPayload(ALICE_UID)));
  await assertSucceeds(
    prefRef.update({
      defaultQuality: "HD_720",
      wifiOnly: false,
      themeMode: "LIGHT",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  // Disallow arbitrary preference document IDs
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("preferences")
      .doc("other_doc")
      .set(validPreferencesPayload(ALICE_UID))
  );
  // Disallow invalid quality enum
  await assertFails(
    prefRef.update({
      defaultQuality: "ULTRA_99K",
      wifiOnly: false,
      themeMode: "LIGHT",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
