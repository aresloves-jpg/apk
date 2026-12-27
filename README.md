# 폴더정리 (Folder Sorter) v1.1.0

안드로이드 휴대폰 안의 파일을 정리하고, 영상·사진을 월별 폴더로 모으고, 선택한 폴더·파일만 USB 등으로 안전하게 복사하는 네이티브 Kotlin 앱입니다.
이전에 만든 Python(Termux) 버전과 같은 정리 규칙과 되돌리기 기록 형식을 사용하지만, **Termux 없이 APK 하나로** 동작합니다.

## v1.1.0 변경점 — 저장 위치 선택 · 외장하드 자동 인식

- **💾 저장 위치 선택 카드**가 세 탭(📁 폴더 정리 · 🎬 영상·사진 · ☑️ 선택 복사)에 모두 들어갔습니다.
  - 감지된 저장소(내장 저장공간 · SD카드 · USB 외장하드)를 **남은 용량/전체 용량**과 함께 보여 줍니다.
  - 외장하드를 **터치 한 번**으로 그 볼륨에 딱 맞는 SAF 권한을 연결하고 저장 위치로 고릅니다. 허용한 권한은 기기에 기억되어 다음 실행부터는 다시 고르지 않습니다.
  - 빠른 선택: `내장 · USB백업대기`, `내장 · 정리됨`, `외장하드 루트`, `외장하드 › 정리됨`, `📁 폴더 직접 선택 (SAF)`, `📁 폴더 선택`.
  - 저장 위치는 `내장 저장공간 › Movies/USB백업대기`, `USB 드라이브 › 정리됨`처럼 **한국어 이름**으로만 표시합니다(`content://…` 주소를 보여 주지 않음).
- **🔌 외장하드 인식 방법**
  - `StorageManager.storageVolumes`(이동식·마운트 상태·설명) + `StorageVolume.directory`(API 30+) + `getExternalFilesDirs` + `/storage/<UUID>` 로 자동 감지합니다.
  - `StatFs` 로 남은/전체 용량을 읽어 `남은 공간 3.40 TB / 4.90 TB` 처럼 보여 줍니다(1TB 이상은 TB 단위).
  - USB가 꽂혔는데 저장소로 보이지 않거나 아예 못 찾으면 **💽 외장하드 인식 도움말** 카드가 자동으로 펼쳐져 3가지를 안내합니다: ① 파일 형식(NTFS vs exFAT/FAT32) ② 전원 부족(보조 전원 허브) ③ OTG 케이블·[외장하드 다시 찾기].
  - `UsbManager` 로 USB 장치 수와 저장장치(외장하드) 감지 여부를 진단 문구에 함께 보여 줍니다.
  - 외장하드를 꽂거나 빼면 `ACTION_MEDIA_MOUNTED`·`UNMOUNTED`·`REMOVED`·`BAD_REMOVAL` 방송을 받아 저장소 목록이 **바로 새로 그려집니다**. 앱 안의 [🔄 외장하드 다시 찾기] 버튼도 있습니다.
- **📁 폴더 정리 탭**에도 저장 위치 선택이 생겼습니다. 기본은 `원래 폴더별로 정리 (기본)`이고, 내장 `정리됨` · 외장하드 루트 · `외장하드 › 정리됨` · 직접 고른 폴더로도 정리할 수 있습니다. 외장하드(SAF)로 저장할 때는 **복사 + SHA-256 검증**(원본 유지)으로 저장합니다.
- `외장하드 › 정리됨` 같은 SAF 하위 폴더 저장을 지원합니다(영상·사진 탭과 선택 복사 탭 모두).

## 주요 기능 (4개 탭)

1. **📁 폴더 정리**
   - Download · Download/KakaoTalk · Pictures/Screenshots(오래된 캡처)를 종류별 폴더(문서·사진·영상·음악·압축·설치파일·기타)로 정리
   - 저장 위치 선택(원래 폴더별 정리 / 내장 `정리됨` / 내장 Movies/USB백업대기 / 외장하드 · SAF)
   - 미리보기 → 정리 실행 → 되돌리기(undo 로그)
2. **🎬 영상·사진 정리**
   - 원본: 휴대폰 전체(DCIM·Movies·Download·Pictures) 또는 직접 고른 폴더(일반 경로 / SAF USB OTG)
   - 저장 위치: 감지된 저장소 카드 — 내장 `정리됨` · `Movies/USB백업대기`, 외장하드 터치 한 번 연결, SAF 직접 선택
   - 크기 필터(전체 0MB 기본, 100MB, 500MB, 1GB, 4GB), 영상/사진 선택
   - 묶기: 월별(YYYY-MM 기본), 월별+위치, 위치별, 연도별, 원본 폴더별 → `영상/`, `사진/` 하위 폴더
   - 파일명 앞 위치 붙이기(이미 정리된 `영상_`·`사진_`·`YYYY-MM_` 접두사는 자동 정리)
   - 방식: **이동(추가 공간 0, 기본)** / **복사 + SHA-256 검증**
   - 4GB 이상 파일 FAT32 경고, 저장 공간 부족 경고, 텅 빈 기존 폴더 정리(되돌리기로 폴더까지 복원)
   - 진행률·현재 파일·중단 버튼
3. **☑️ 선택 복사**
   - 내부 저장소 또는 SAF(USB OTG) 트리 탐색, 폴더·파일 체크, 선택 개수·총 용량·FAT32 경고
   - 저장 위치 선택 카드 — 외장하드 한 번에 연결, `외장하드 › 정리됨`, [🔄 외장하드 다시 찾기]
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
- USB OTG·외장하드는 **저장 위치 카드에서 터치 한 번(SAF)** 으로 권한을 연결합니다(복사 전용). 허용한 SAF 권한은 기기에 기억됩니다.
- 외장하드 인식 진단을 위해 `UsbManager` 로 USB 장치 목록을 읽습니다(권한 요청 없음, `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`).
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
- 패키지: `com.foldersorter.app` · versionName `1.1.0` (versionCode 2)
