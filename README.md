# 25/15/50/10 Finance Rule Manager

A full-stack personal finance manager built with **Java 21 + Spring Boot 3**, **HTML/CSS/JavaScript**, **Supabase PostgreSQL**, **Supabase Storage**, and **OpenPDF**, packaged with **Docker** for **Render** free-tier deployment.

## Features
- **25/15/50/10 Auto-Split Income**: Live split preview in UI and exact remainder allocation into the `10%` bucket on the backend (`BigDecimal` + `NUMERIC(12,2)`).
- **Direct Bucket In / Out**: Add starting balances/top-ups (`DIRECT_IN`) or record expenses (`OUT`) per bucket. Negative balances are supported and highlighted in red.
- **Borrow & Pending Refunds Tracker**: Borrow between buckets, track `PENDING` / `PARTIAL` / `SETTLED` records, and perform partial or full refunds.
- **Date-Range PDF Reports**: Download formatted PDFs via OpenPDF containing current bucket balances + Net Total, filtered transactions, and borrow/refund history.
- **Document Vault**: Upload, view inline, and delete files (up to 20MB) stored in a private Supabase Storage bucket.
- **Authentication**:
  - Custom `app_users` + `otp_verifications` with BCrypt and stateless JWT (`jjwt`).
  - Email OTP registration & password reset via Gmail SMTP (with Spam/Junk folder notice).
  - Optional Google Identity Services ("Continue with Google") when `GOOGLE_CLIENT_ID` is configured.
  - Permanent seeded accounts (`Arnav6` and `asdfghjkl;'`) initialized on startup.

## Supabase Setup
1. Create a new Supabase project.
2. Open **SQL Editor** and run [`supabase_schema.sql`](supabase_schema.sql).
3. Go to **Storage** -> create a **private** bucket named `user-documents` (or match `SUPABASE_STORAGE_BUCKET`).
4. Go to **Project Settings -> Database -> Connection string -> URI / Session Pooler** (port `5432`, IPv4 compatible for Render) and construct `DB_URL`:
   `jdbc:postgresql://aws-0-<REGION>.pooler.supabase.com:5432/postgres?sslmode=require`
5. Go to **Project Settings -> API** and copy `Project URL` (`SUPABASE_URL`) and `service_role` / secret key (`SUPABASE_SECRET_KEY`).

## Gmail SMTP Setup (for OTP)
1. Enable 2-Step Verification on your Google Account.
2. Create an **App Password** for Mail.
3. Set `MAIL_USERNAME` to your Gmail address and `MAIL_PASSWORD` to the 16-character App Password.

## Local Run
1. Copy `.env.example` to `.env` and fill in your environment variables.
2. Run:
   ```bash
   mvn spring-boot:run
   ```
3. Open `http://localhost:8080`.

## Render Free-Tier Deployment
1. Push this repository to GitHub.
2. In Render, click **New + -> Blueprint** (uses `render.yaml`) or **New + -> Web Service** (Docker runtime, Free plan).
3. Set all environment variables listed in `.env.example` (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `SUPABASE_URL`, `SUPABASE_SECRET_KEY`, `SUPABASE_STORAGE_BUCKET`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `GOOGLE_CLIENT_ID`, `JWT_SECRET`).
4. Deploy! The container runs with `-Xmx384m` to stay comfortably within Render's 512MB free-tier memory limit.
