import { initializeApp, cert, applicationDefault, getApps } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { getMessaging } from "firebase-admin/messaging";

/**
 * Initializes Firebase Admin SDK from env JSON or GOOGLE_APPLICATION_CREDENTIALS
 * without storing any credentials inside the repository.
 */
export function initFirebaseAdmin({ projectId, serviceAccountJson }) {
  if (getApps().length === 0) {
    if (serviceAccountJson) {
      const parsed = JSON.parse(serviceAccountJson);
      initializeApp({
        credential: cert(parsed),
        projectId: projectId || parsed.project_id
      });
    } else if (process.env.GOOGLE_APPLICATION_CREDENTIALS) {
      initializeApp({
        credential: applicationDefault(),
        projectId: projectId || undefined
      });
    } else {
      throw new Error(
        "Firebase Admin credentials missing. Set FIREBASE_SERVICE_ACCOUNT_JSON or GOOGLE_APPLICATION_CREDENTIALS."
      );
    }
  }

  const auth = getAuth();
  const db = getFirestore();
  const messaging = getMessaging();

  return {
    auth,
    db,
    messaging,
    async verifyIdToken(idToken) {
      if (!idToken || typeof idToken !== "string") {
        throw new Error("Missing Firebase ID token");
      }
      const decoded = await auth.verifyIdToken(idToken, true);
      return {
        uid: decoded.uid,
        email: decoded.email || null
      };
    }
  };
}
