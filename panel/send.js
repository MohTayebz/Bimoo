const { initializeApp, cert } = require("firebase-admin/app");
const { getMessaging } = require("firebase-admin/messaging");

const { FIREBASE_KEY, APP, TITLE, BODY } = process.env;
if (!FIREBASE_KEY) {
  console.error("Missing secret FIREBASE_KEY");
  process.exit(1);
}
initializeApp({ credential: cert(JSON.parse(FIREBASE_KEY)) });

getMessaging()
  .send({ topic: APP, notification: { title: TITLE, body: BODY }, android: { priority: "high" } })
  .then(() => console.log("Sent to " + APP))
  .catch((e) => { console.error(e.message); process.exit(1); });
