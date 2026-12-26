const functions = require("firebase-functions");
const admin = require("firebase-admin");
const nodemailer = require("nodemailer");

admin.initializeApp();

/**
 * Cloud Function triggered automatically when a new user profile
 * is created in Cloud Firestore (/users/{userId}).
 *
 * Sends a real-time email notification to the configured administrator
 * (ADMIN_EMAIL_RECIPIENT) without exposing SMTP credentials in frontend client code.
 */
exports.onNewUserRegistered = functions.firestore
  .document("users/{userId}")
  .onCreate(async (snap, context) => {
    const userData = snap.data();
    const adminEmail = String(process.env.ADMIN_EMAIL_RECIPIENT || "").trim();
    const smtpUser = String(process.env.SMTP_USER || "").trim();
    const smtpPass = String(process.env.SMTP_PASS || "");

    const fullName = userData.fullName || "New Nursing Member";
    const email = userData.email || "No email specified";
    const role = userData.role || "Student";
    const registrationDate = userData.registrationDateTime || new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata" });

    if (!adminEmail) {
      console.error("[Admin Notification] ADMIN_EMAIL_RECIPIENT is not configured; skipping email dispatch.");
      return;
    }

    const emailSubject = "New User Registration - Nursing Library";
    const emailBody = `A new user has joined Nursing Library.\n\nName: ${fullName}\nEmail: ${email}\nRole: ${role}\nRegistration Date: ${registrationDate}\n`;

    console.log(`[Admin Notification] Triggered for ${email} (${role})`);

    // Configure your production SMTP transport using environment secrets:
    // firebase functions:secrets:set ADMIN_EMAIL_RECIPIENT SMTP_USER SMTP_PASS
    const canSendEmail = Boolean(smtpUser && smtpPass);
    const transporter = canSendEmail
      ? nodemailer.createTransport({
          service: process.env.SMTP_SERVICE || "gmail",
          auth: {
            user: smtpUser,
            pass: smtpPass
          }
        })
      : null;

    const mailOptions = {
      from: `"Nursing Library Platform" <${smtpUser}>`,
      to: adminEmail,
      subject: emailSubject,
      text: emailBody
    };

    try {
      if (transporter) {
        await transporter.sendMail(mailOptions);
        console.log("[Admin Notification] Email delivered successfully.");
      } else {
        console.log("[Admin Notification] SMTP_USER/SMTP_PASS not set. Notification queued & logged.");
      }

      // Record dispatch status in admin_notifications collection
      await admin.firestore().collection("admin_notifications").add({
        recipient: adminEmail,
        subject: emailSubject,
        userName: fullName,
        userEmail: email,
        userRole: role,
        registrationDate: registrationDate,
        createdAt: admin.firestore.FieldValue.serverTimestamp(),
        status: transporter ? "DELIVERED" : "LOGGED"
      });
    } catch (error) {
      console.error("[Admin Notification] Error sending notification email:", error);
    }
  });
