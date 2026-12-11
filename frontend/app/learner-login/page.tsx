"use client";

import { useState } from "react";
import Image from "next/image";
import styles from "./login.module.css";
import { useRouter } from "next/navigation";
import { Banner, Button, Form } from "@douyinfe/semi-ui";
import { loginLearnerCenter } from "@/features/auth/learner-session";

export default function LearnerLoginPage() {
  const router = useRouter();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  return (
    <main className={styles.page}>
      <div className={styles.art} aria-hidden="true">
        <Image src="/images/login-training.webp" alt="" fill priority sizes="100vw" />
      </div>
      <section className={styles.panel} aria-labelledby="learner-login-title">
        <Image src="/casela-logo.png" alt="CASELA Technologies" width={160} height={42} className={styles.logo} />
        <h1 id="learner-login-title" className={styles.title}>学员个人中心</h1>
        <p className={styles.intro}>使用培训登记的姓名和手机号登录。</p>
        {error && <Banner type="danger" description={error} />}
        <Form onSubmit={async (values) => {
          setBusy(true);
          setError("");
          try {
            await loginLearnerCenter(String(values.name), String(values.phone));
            router.replace("/learner");
          } catch (e) {
            setError(e instanceof Error ? e.message : "登录失败，请重试");
          } finally {
            setBusy(false);
          }
        }}>
          <Form.Input size="large" field="name" label="姓名" autoComplete="name" maxLength={100} placeholder="请输入姓名"
            rules={[{ required: true, whitespace: true, message: "请输入姓名" }]} />
          <Form.Input size="large" field="phone" label="手机号" type="tel" autoComplete="tel" maxLength={11} placeholder="请输入11位手机号"
            rules={[{ required: true, message: "请输入手机号" }, { pattern: /^1\d{10}$/, message: "请输入正确的手机号" }]} />
          <Button htmlType="submit" theme="solid" block size="large" loading={busy} className={styles.submit}>进入个人中心</Button>
        </Form>
      </section>
    </main>
  );
}
