import "dotenv/config";
import path from "node:path";
import { loadConfig } from "./config.js";
import { initFirebaseAdmin } from "./auth.js";
import { FirestorePairingStore } from "./pairingService.js";
import { createSignalingServer } from "./server.js";

const config = loadConfig();
const firebase = initFirebaseAdmin({
  projectId: config.firebaseProjectId,
  serviceAccountJson: config.firebaseServiceAccountJson
});

const pairingStore = new FirestorePairingStore(firebase.db);

async function sendPushWake({ fcmToken, targetDeviceId, fromDeviceId }) {
  try {
    await firebase.messaging.send({
      token: fcmToken,
      android: { priority: "high" },
      data: {
        type: "REMOTE_WAKE",
        targetDeviceId,
        fromDeviceId,
        ts: String(Date.now())
      }
    });
    return { sent: true };
  } catch (err) {
    return { sent: false, error: err.message };
  }
}

const instance = createSignalingServer({
  config,
  verifyIdToken: firebase.verifyIdToken,
  pairingStore,
  sendPushWake,
  remoteWebDir: path.resolve(import.meta.dirname, "../../../remote-web")
});

const port = await instance.listen(config.port);
console.log(`AirLink signaling server listening on port ${port}`);

for (const signal of ["SIGINT", "SIGTERM"]) {
  process.on(signal, async () => {
    await instance.close();
    process.exit(0);
  });
}
