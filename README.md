# Web Distill Proxy — 초저속·고지연 환경용 범용 웹 증류 및 세션 대행 프록시

수십 kbps(2~6 KB/s) 대역폭과 800~2,000 ms 고지연(RTT) 환경에서 현대 웹사이트를 쾌적하게 탐색하기 위한 **2노드 분리형 프록시 시스템(ARM64 원격 서버 + Non-Root Android 클라이언트)** 구현체입니다.

## 프로젝트 구조

```text
web-distill-proxy/
├── shared/
│   └── PROTOCOL.md                 # 16B 바이너리 프레임 및 P0~P3 멀티플렉싱 규격
├── server/                         # ARM64 단일 노드 원격 프록시 서버
│   ├── main.py                     # TLS 1.3 영속 터널 서버 및 요청 라우터
│   ├── protocol.py                 # 960B 청크 프레임 인코더/디코더
│   ├── scheduler.py                # Timeout Shield RAM 캐시 + P0~P3 우선순위 스케줄러
│   ├── browser_pool.py             # 상주형 Playwright Chromium 풀 + 리소스 필터
│   ├── distiller.py                # 범용 시맨틱 DOM 증류기 + Action/Image ID 매핑
│   ├── ir_codec.py                 # CBOR DocumentIR + URL 테이블 인터닝 + 이중 모드 Zstd
│   ├── diff_engine.py              # 상태 기반 블록 DOM Diff (ADD/DEL/REPLACE)
│   ├── image_optimizer.py          # 온디맨드 <=320px 초저용량 AVIF/WebP 변환기
│   ├── auth_vault.py               # 영속 프로필 격리, 암호화 세션 이식, Keep-Alive 워커
│   ├── requirements.txt
│   └── Dockerfile
├── android-client/                 # Non-Root Kotlin Android 앱
│   └── app/src/main/java/com/webdistill/client/
│       ├── protocol/FrameCodec.kt  # 바이너리 프레임 코덱
│       ├── net/TunnelClient.kt     # 영속 TLS 1.3 터널 + 자동 재연결/RESUME
│       ├── codec/IrDecoder.kt      # zstd-jni 사전/스트리밍 복원
│       ├── db/CacheDatabase.kt     # Room SQLite 페이지 및 미완료 청크 캐시
│       └── ui/
│           ├── LocalHtmlRenderer.kt # 앱 내장 CSS/템플릿 기반 로컬 HTML 렌더러
│           └── MainActivity.kt      # WebView 브리지 및 주소창/테마 UI
├── tools/
│   ├── train_dict.py               # 64~112KB 범용 Zstd 공유 사전 학습기
│   ├── import_session.py           # 경로 A: 신뢰 환경 OAuth 세션 추출·암호화 도구
│   ├── cli_client.py               # 터널 프로토콜 및 단절 이어받기(RESUME) CLI 테스트기
│   └── netem_sim.sh                # Linux tc netem (30 kbps, RTT 1,200ms) 시뮬레이터
├── tests/
│   └── test_core.py                # 코어 파이프라인 자동화 단위 테스트
└── docker-compose.yml
```

## 빠른 시작 (ARM64 서버)

```bash
# 1. 의존성 설치 및 Chromium 브라우저 설치
pip install -r server/requirements.txt
playwright install chromium

# 2. 단위 테스트 실행
python3 -m unittest discover -s tests -v

# 3. 프록시 서버 실행 (TLS 1.3 운영 시 --cert / --key 지정)
python3 -m server.main --host 0.0.0.0 --port 8443

# 4. CLI 클라이언트로 동작 및 단절 이어받기(RESUME) 검증
python3 -m tools.cli_client --url https://example.com --simulate-drop
```

## 초저속 망 시뮬레이션 (Linux `tc netem`)

```bash
sudo bash tools/netem_sim.sh start lo   # 30 kbps, RTT 1,200ms 적용
# ... CLI 클라이언트 테스트 ...
sudo bash tools/netem_sim.sh stop lo    # 원복
```

## Google OAuth 등 세션 이식 (경로 A)

```bash
python3 -m tools.import_session --url https://accounts.google.com --profile google_main
```
