// Firebase Web SDK Configuration for Nursing Library
import { initializeApp, getApps, getApp } from "firebase/app";
import { getAuth } from "firebase/auth";
import { getFirestore } from "firebase/firestore";

export const firebaseConfig = {
  apiKey: "AIzaSyCtJvqOrus5fPwYqr5uppwqyKxcvx2bFck",
  authDomain: "nursing-library-79f9f.firebaseapp.com",
  projectId: "nursing-library-79f9f",
  storageBucket: "nursing-library-79f9f.firebasestorage.app",
  messagingSenderId: "394426677732",
  appId: "1:394426677732:web:0ff13196b35a2ca876eff1"
};

// Initialize Firebase once
const app = getApps().length === 0 ? initializeApp(firebaseConfig) : getApp();

// Initialize Firebase Authentication & Cloud Firestore
export const auth = getAuth(app);
export const db = getFirestore(app);

export default app;
