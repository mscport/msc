# Fullscreen + Auto-Download Android APK Builder (Mobile Only)

কোনো কম্পিউটার ছাড়াই সরাসরি GitHub Actions দিয়ে **Fullscreen + Auto-Download** Android APK তৈরি করার রেডি প্রোজেক্ট।

## ফিচারসমূহ
- **True Full Screen (Immersive Mode):** স্ট্যাটাস বার ও ন্যাভিগেশন বার লুকানো থাকে (সোয়াইপ করলে সাময়িকভাবে দেখাবে)।
- **Portrait ডিফল্ট + Landscape সাপোর্ট:** ফোনে স্বাভাবিকভাবে Portrait মোডে খুলবে এবং ফোন ঘোরালে পেজ রিলোড না হয়েই Landscape মোডে কাজ করবে।
- **Smart Auto-Download:** সাধারণ `http/https` লিংক, `blob:` URL এবং `data:` (Base64 PDF/Image/CSV) — সব ফাইল সরাসরি ফোনের **Downloads** ফোল্ডারে সেভ হবে।
- **ফাইল আপলোড ও ব্যাক বাটন:** `<input type="file">` ও ব্যাক বাটন সাপোর্ট যুক্ত আছে।

## কীভাবে ব্যবহার করবেন (মোবাইল থেকে)
1. GitHub-এ একটি নতুন Repository তৈরি করুন।
2. এই ZIP ফাইলটি আনজিপ করে ভেতরের সব ফাইল (`.github` ফোল্ডারসহ) আপনার Repository-তে আপলোড করুন।
3. **আপনার সোর্স সেট করুন:**
   - **লোকাল HTML ব্যবহার করতে:** `app/src/main/assets/index.html` ফাইলটি বদলে আপনার নিজের HTML ফাইল দিন।
   - **লাইভ URL ব্যবহার করতে:** `app/src/main/java/com/custom/fullscreenapp/MainActivity.kt` ফাইলে `APP_URL = ""` এর ভেতর আপনার ওয়েবসাইটের লিংক দিন (যেমন `APP_URL = "https://example.com"`)।
4. **অ্যাপের নাম বদলাতে:** `app/src/main/res/values/strings.xml` ফাইলে `My Web App` বদলে আপনার অ্যাপের নাম লিখুন।
5. এবার GitHub-এ **Actions** ট্যাবে যান → **Build Fullscreen Auto-Download APK** ওয়ার্কফ্লো রান করুন (বা যেকোনো ফাইল সেভ করলেই অটোমেটিক রান হবে)।
6. ২–৩ মিনিট পর নিচে **Artifacts** সেকশন থেকে `Fullscreen-AutoDownload-APK` ডাউনলোড করে আনজিপ করলেই আপনার `app-debug.apk` পেয়ে যাবেন!
