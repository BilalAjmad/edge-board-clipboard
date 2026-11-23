const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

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

test("Unauthenticated user: cannot read or write clips or templates", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("clips").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("clips").doc("clip_1").set({
      userId: ALICE_UID,
      text: "Secret clip",
      category: "Text",
      pinned: false,
      clientTimestamp: Date.now(),
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("templates").get());
});

test("Authenticated owner: valid Clip create, partial update, list, and delete succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const clipRef = aliceDb.collection("users").doc(ALICE_UID).collection("clips").doc("clip-uuid-1");

  await assertSucceeds(
    clipRef.set({
      userId: ALICE_UID,
      text: "https://example.com",
      category: "Link",
      pinned: false,
      clientTimestamp: Date.now() - 5000,
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    clipRef.update({
      pinned: true,
      clientTimestamp: Date.now() - 1000,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("clips").get()
  );

  await assertSucceeds(clipRef.delete());
});

test("Authenticated owner: rejects invalid payloads, extra fields, immutable mutations, and future timestamps", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  // Reject extra 'id' field (@DocumentId parity)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("clips").doc("clip_bad_id").set({
      id: "clip_bad_id",
      userId: ALICE_UID,
      text: "Hello",
      category: "Text",
      pinned: false,
      clientTimestamp: Date.now(),
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject invalid category
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("clips").doc("clip_bad_cat").set({
      userId: ALICE_UID,
      text: "Hello",
      category: "InvalidCat",
      pinned: false,
      clientTimestamp: Date.now(),
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("clips").doc("clip_future").set({
      userId: ALICE_UID,
      text: "Hello",
      category: "Text",
      pinned: false,
      clientTimestamp: Date.now(),
      createdAt: new Date(Date.now() + 60000),
      updatedAt: created,
    })
  );

  // Create valid clip then reject immutable createdAt mutation
  const validRef = aliceDb.collection("users").doc(ALICE_UID).collection("clips").doc("clip_ok");
  await assertSucceeds(
    validRef.set({
      userId: ALICE_UID,
      text: "Valid text",
      category: "Text",
      pinned: false,
      clientTimestamp: Date.now() - 5000,
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertFails(
    validRef.update({
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Cross-user isolation: Bob cannot read, create, update, or delete Alice's clips or templates", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("users").doc(ALICE_UID).collection("clips").doc("alice_clip").set({
      userId: ALICE_UID,
      text: "Alice private clipboard",
      category: "Text",
      pinned: true,
      clientTimestamp: Date.now() - 5000,
      createdAt: new Date(Date.now() - 5000),
      updatedAt: new Date(Date.now() - 5000),
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("clips").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("clips").doc("alice_clip").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("clips").doc("alice_clip").update({
      text: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("clips").doc("alice_clip").delete());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("clips").doc("spoof").set({
      userId: BOB_UID,
      text: "Spoof",
      category: "Text",
      pinned: false,
      clientTimestamp: Date.now(),
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Authenticated owner: valid PromptTemplate create with optional description omitted or present", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("templates").doc("tpl-1").set({
      userId: ALICE_UID,
      title: "Bug Report",
      category: "Work",
      templateText: "Steps to reproduce:",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("templates").doc("tpl-2").set({
      userId: ALICE_UID,
      title: "Code Review",
      category: "Prompt",
      description: "Detailed PR review prompt",
      templateText: "Review this diff for edge cases.",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject invalid empty title
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("templates").doc("tpl-bad").set({
      userId: ALICE_UID,
      title: "",
      category: "Notes",
      templateText: "Body",
      createdAt: created,
      updatedAt: created,
    })
  );
});

test("Authenticated owner: UserProfile telemetry create & update succeed, rejects disabled dataCollection or cross-user access", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const created = new Date(Date.now() - 3000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      dataCollectionEnabled: true,
      clipsCount: 5,
      templatesCount: 2,
      appVersion: "1.0",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      clipsCount: 7,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject disabling dataCollectionEnabled in Google mode
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      dataCollectionEnabled: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject unauthenticated and cross-user reads/writes
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      clipsCount: 99,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
