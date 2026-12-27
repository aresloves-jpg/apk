# 폴더정리 (Folder Sorter)

안드로이드 휴대폰 안의 파일을 정리하고, 영상·사진을 월별 폴더로 모으고, 선택한 폴더·파일만 USB 등으로 안전하게 복사하는 네이티브 Kotlin 앱입니다.
이전에 만든 Python(Termux) 버전과 같은 정리 규칙과 되돌리기 기록 형식을 사용하지만, **Termux 없이 APK 하나로** 동작합니다.

## 주요 기능 (4개 탭)

1. **📁 폴더 정리**
   - Download · Download/KakaoTalk · Pictures/Screenshots(오래된 캡처)를 종류별 폴더(문서·사진·영상·음악·압축·설치파일·기타)로 정리
   - 미리보기 → 정리 실행 → 되돌리기(undo 로그)
2. **🎬 영상·사진 정리**
   - 원본: 휴대폰 전체(DCIM·Movies·Download·Pictures) 또는 직접 고른 폴더(일반 경로 / SAF USB OTG)
   - 크기 필터(전체 0MB 기본, 100MB, 500MB, 1GB, 4GB), 영상/사진 선택
   - 묶기: 월별(YYYY-MM 기본), 월별+위치, 위치별, 연도별, 원본 폴더별 → `영상/`, `사진/` 하위 폴더
   - 파일명 앞 위치 붙이기(이미 정리된 `영상_`·`사진_`·`YYYY-MM_` 접두사는 자동 정리)
   - 방식: **이동(추가 공간 0, 기본)** / **복사 + SHA-256 검증**
   - 4GB 이상 파일 FAT32 경고, 저장 공간 부족 경고, 텅 빈 기존 폴더 정리(되돌리기로 폴더까지 복원)
   - 진행률·현재 파일·중단 버튼
3. **☑️ 선택 복사**
   - 내부 저장소 또는 SAF(USB OTG) 트리 탐색, 폴더·파일 체크, 선택 개수·총 용량·FAT32 경고
   - SHA-256 검증 복사 + 진행률 + 중단, 선택한 것만 원본 삭제(옵션)
4. **📜 기록**
   - `undo_*.json` 되돌리기 기록과 `video_usb_*.json` 정리 기록 목록
   - 기록별 되돌리기 실행 (원래 자리에 같은 이름이 있으면 `_1`, `_2`로 복원)

## 안전 규칙

- 덮어쓰지 않음: 같은 이름이 있고 내용(SHA-256)이 같으면 건너뛰고, 다르면 `_1`, `_2`…를 붙입니다.
- 복사는 임시 `.copying` 파일에 쓴 뒤 크기와 SHA-256이 일치할 때만 최종 이름으로 바꿉니다.
- 미리보기 없이 실행되지 않습니다. 미리보기 후 설정을 바꾸면 다시 미리보기해야 합니다.
- 영상·사진 파일을 영구 삭제하지 않습니다(명시적으로 옵션을 켠 "검증 통과 원본 삭제"만 예외).
- 이동·정리 기록은 `Documents/FolderSorterLogs/undo_YYYYMMDD_HHMMSS.json` 에 저장됩니다.

## 권한

- **모든 파일 접근(MANAGE_EXTERNAL_STORAGE)**: Android 11 이상에서 저장소 파일을 읽고 옮기기 위해 앱 안의 버튼으로 설정 화면을 엽니다.
- Android 10 이하: 저장소 읽기/쓰기 권한을 요청합니다.
- USB OTG처럼 일반 경로로 접근하기 어려운 저장 장치는 **SAF(폴더 선택기)**로 고를 수 있습니다(복사 전용).
- 작업 중에는 화면을 켜 둠(FLAG_KEEP_SCREEN_ON) + 부분 wake lock을 사용합니다.

## 빌드

필요한 것: JDK 17, Android SDK(platform 34, build-tools 34.0.0), Gradle 8.7 이상.

```
gradle testDebugUnitTest assembleDebug
```

빌드 결과: `app/build/outputs/apk/debug/app-debug.apk`

### GitHub Actions 자동 빌드

`docs/github-workflows/build-apk.yml` 에 워크플로 파일이 준비되어 있습니다.
저장소의 **Settings → Actions** 가 켜져 있고 워크플로 파일을 추가할 수 있는 권한이 있으면,
이 파일을 `.github/workflows/build-apk.yml` 로 복사해 두었을 때 `main` 브랜치 푸시마다 자동으로 실행됩니다:
1. JDK 17 + Android SDK + Gradle 8.7 준비
2. `testDebugUnitTest` (순수 Kotlin 로직 단위 테스트)
3. `assembleDebug` 로 디버그 APK 빌드
4. 아티팩트 `FolderSorter-debug` 업로드 및 `apk-latest` 릴리스에 `FolderSorter-debug.apk` 첨부

## 설치

1. GitHub Releases에서 `FolderSorter-debug.apk`를 내려받습니다.
2. 휴대폰에서 APK를 열고, 안내가 나오면 "이 출처의 앱 설치 허용"을 켠 뒤 설치합니다.
3. 앱을 열고 맨 위의 **[모든 파일 접근 허용 설정 열기]** 를 눌러 권한을 허용합니다.

## 기술 정보

- Kotlin 1.9.24 · Android Gradle Plugin 8.5.2 · Gradle 8.7 · compileSdk/targetSdk 34 · minSdk 26
- ViewBinding + Material 3, 코루틴 기반 백그라운드 작업
- 패키지: `com.foldersorter.app`
