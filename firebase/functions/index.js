const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");

initializeApp();

// Tells the camera owner that an approved viewer is asking to watch while the camera is off.
// It only shows a notification; the camera can only be started on the device itself.
exports.notifyViewRequest = onDocumentCreated(
  "devices/{deviceId}/sessions/{sessionId}",
  async (event) => {
    const device = getFirestore().doc(`devices/${event.params.deviceId}`);
    const snapshot = await device.get();
    if (!snapshot.exists || snapshot.get("streaming") === true) return;
    const push = await device.collection("private").doc("push").get();
    const token = push.get("token");
    if (!token) return;
    await getMessaging().send({
      token,
      data: { type: "view_request", deviceId: event.params.deviceId },
      android: { priority: "high", ttl: 60 * 1000 },
    });
  },
);
