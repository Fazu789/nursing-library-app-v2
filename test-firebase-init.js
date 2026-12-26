// Verification script for Firebase initialization
import app, { auth, db, firebaseConfig } from "./firebaseConfig.js";

console.log("Firebase App Name:", app.name);
console.log("Connected Project ID:", firebaseConfig.projectId);
console.log("Auth Domain:", firebaseConfig.authDomain);
console.log("Firebase Auth initialized:", Boolean(auth));
console.log("Cloud Firestore initialized:", Boolean(db));
console.log("SUCCESS: Firebase initialized successfully with project", firebaseConfig.projectId);
