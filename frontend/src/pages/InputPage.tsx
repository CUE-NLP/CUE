import { tw } from '../tailwindStyles'
import { useEffect, useRef, useState } from 'react'
import { BottomNav, Brand, Button } from '../components/ui'
type Mode = 'keyboard' | 'voice'
type SpeechResult = { isFinal: boolean; 0: { transcript: string } }
type SpeechEvent = { resultIndex: number; results: ArrayLike<SpeechResult> }
type SpeechRecognitionLike = {
  lang: string
  continuous: boolean
  interimResults: boolean
  onstart: (() => void) | null
  onaudiostart: (() => void) | null
  onspeechstart: (() => void) | null
  onresult: ((event: SpeechEvent) => void) | null
  onerror: ((event: { error: string }) => void) | null
  onend: (() => void) | null
  start(): void
  stop(): void
}
type SpeechConstructor = new () => SpeechRecognitionLike
function speechConstructor(): SpeechConstructor | undefined {
  const browser = window as Window & {
    SpeechRecognition?: SpeechConstructor
    webkitSpeechRecognition?: SpeechConstructor
  }
  return browser.SpeechRecognition || browser.webkitSpeechRecognition
}
function KeyboardIcon() {
  return (
    <svg width="18" height="18" viewBox="0 0 20 20" fill="none" aria-hidden="true">
      <rect x="2" y="5" width="16" height="10" rx="2" stroke="currentColor" strokeWidth="1.6" />
      <path
        d="M5.5 8.5h1M9.5 8.5h1M13.5 8.5h1M6.5 11.5h7"
        stroke="currentColor"
        strokeWidth="1.6"
        strokeLinecap="round"
      />
    </svg>
  )
}
function MicIcon({ size }: { size: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 20 20" fill="none" aria-hidden="true">
      <rect x="7" y="2.5" width="6" height="10" rx="3" stroke="currentColor" strokeWidth="1.6" />
      <path
        d="M4.5 10a5.5 5.5 0 0 0 11 0M10 15.5V18"
        stroke="currentColor"
        strokeWidth="1.6"
        strokeLinecap="round"
      />
    </svg>
  )
}

export default function InputPage({
  raw,
  setRaw,
  back,
  review,
  busy,
  onError,
  home = false,
  go,
  alerts,
}: {
  raw: string
  setRaw: (next: string | ((old: string) => string)) => void
  back: () => void
  review: (text?: string) => void
  busy: boolean
  onError: (error: unknown) => void
  home?: boolean
  go?: (page: 'home' | 'leaderboard' | 'mine' | 'settings') => void
  alerts?: () => void
}) {
  const [mode, setMode] = useState<Mode>('keyboard'),
    [interim, setInterim] = useState(''),
    [recording, setRecording] = useState(false),
    [seconds, setSeconds] = useState(0)
  const recognition = useRef<SpeechRecognitionLike | null>(null)
  const rawRef = useRef(raw)
  rawRef.current = raw
  const reviewAfterStop = useRef(false)
  const recognitionError = useRef(false)
  const [speechStatus, setSpeechStatus] = useState('')
  const voiceInput = useRef<HTMLTextAreaElement>(null)
  const insertion = useRef<{ start: number; end: number } | null>(null)
  const pendingCaret = useRef<number | null>(null)
  const meterStream = useRef<MediaStream | null>(null)
  const meterContext = useRef<AudioContext | null>(null)
  const meterFrame = useRef<number | null>(null)
  const meterActive = useRef(false)
  const waveform = useRef<HTMLDivElement>(null)
  function stopMeter() {
    meterActive.current = false
    if (meterFrame.current != null) cancelAnimationFrame(meterFrame.current)
    meterFrame.current = null
    meterStream.current?.getTracks().forEach((track) => track.stop())
    meterStream.current = null
    void meterContext.current?.close()
    meterContext.current = null
    waveform.current
      ?.querySelectorAll('i')
      .forEach((bar) => ((bar as HTMLElement).style.height = '5px'))
  }
  async function startMeter() {
    if (!navigator.mediaDevices?.getUserMedia) return
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
      if (!meterActive.current) {
        stream.getTracks().forEach((track) => track.stop())
        return
      }
      const context = new AudioContext()
      const source = context.createMediaStreamSource(stream)
      const analyser = context.createAnalyser()
      analyser.fftSize = 1024
      source.connect(analyser)
      meterStream.current = stream
      meterContext.current = context
      const samples = new Uint8Array(analyser.fftSize)
      const render = () => {
        if (!meterActive.current) return
        analyser.getByteTimeDomainData(samples)
        const level = Math.sqrt(
          samples.reduce((sum, value) => sum + ((value - 128) / 128) ** 2, 0) / samples.length,
        )
        waveform.current?.querySelectorAll('i').forEach((bar, index) => {
          const shape = 0.45 + 0.55 * Math.abs(Math.sin(index * 1.7 + performance.now() / 130))
          ;(bar as HTMLElement).style.height = `${Math.min(44, 5 + level * 165 * shape)}px`
        })
        meterFrame.current = requestAnimationFrame(render)
      }
      render()
    } catch {
      // 음성 인식은 별도로 동작한다. 진폭 권한이 없으면 파형을 기본 높이로 둔다.
    }
  }
  useEffect(
    () => () => {
      reviewAfterStop.current = false
      recognition.current?.stop()
      stopMeter()
    },
    [],
  )
  useEffect(() => {
    if (!recording) return
    const timer = window.setInterval(() => setSeconds((old) => old + 1), 1000)
    return () => clearInterval(timer)
  }, [recording])
  useEffect(() => {
    if (pendingCaret.current == null || !voiceInput.current) return
    voiceInput.current.setSelectionRange(pendingCaret.current, pendingCaret.current)
    pendingCaret.current = null
  }, [raw])
  function rememberSelection(input: HTMLTextAreaElement) {
    insertion.current = { start: input.selectionStart, end: input.selectionEnd }
  }
  function stop(andReview = false) {
    reviewAfterStop.current = andReview
    recognition.current?.stop()
    stopMeter()
    setRecording(false)
  }
  function start() {
    recognitionError.current = false
    setSpeechStatus('브라우저 음성 인식 시작을 요청하는 중입니다.')
    const Speech = speechConstructor()
    if (!Speech) {
      setSpeechStatus('이 브라우저에서는 음성 받아쓰기를 시작할 수 없습니다.')
      onError(
        new Error(
          '이 브라우저는 음성 받아쓰기를 지원하지 않습니다. Chrome에서 시도하거나 키보드로 입력해 주세요.',
        ),
      )
      return
    }
    const instance = new Speech()
    instance.lang = 'ko-KR'
    instance.continuous = true
    instance.interimResults = true
    instance.onstart = () => setSpeechStatus('음성 인식이 시작됐습니다. 말씀해 주세요.')
    instance.onaudiostart = () => setSpeechStatus('마이크가 연결됐습니다. 말씀해 주세요.')
    instance.onspeechstart = () =>
      setSpeechStatus('목소리를 듣고 있습니다. 텍스트로 바꾸는 중입니다.')
    instance.onresult = (event) => {
      let final = '',
        partial = ''
      for (let i = event.resultIndex; i < event.results.length; i++) {
        const result = event.results[i]
        if (result.isFinal) final += `${result[0].transcript.trim()} `
        else partial += result[0].transcript
      }
      if (final) {
        const old = rawRef.current
        const start = Math.min(insertion.current?.start ?? old.length, old.length)
        const end = Math.min(insertion.current?.end ?? old.length, old.length)
        const before = old.slice(0, start)
        const after = old.slice(end)
        const spoken = final.trim()
        const leading = before && !/\s$/.test(before) ? ' ' : ''
        const trailing = after && !/^[\s,.!?…]/.test(after) ? ' ' : after ? '' : ' '
        const updated = `${before}${leading}${spoken}${trailing}${after}`.slice(0, 10000)
        const caret = Math.min(
          before.length + leading.length + spoken.length + trailing.length,
          updated.length,
        )
        insertion.current = { start: caret, end: caret }
        pendingCaret.current = caret
        rawRef.current = updated
        setRaw(updated)
      }
      if (final || partial) setSpeechStatus('받아쓰기 결과가 입력되고 있습니다.')
      setInterim(partial)
    }
    instance.onerror = (event) => {
      recognitionError.current = true
      setSpeechStatus(
        `음성 인식 오류: ${event.error}. 마이크 권한과 브라우저 연결을 확인해 주세요.`,
      )
      onError(
        new Error(
          `음성 인식 오류: ${event.error}. 마이크 권한을 확인하거나 키보드로 입력해 주세요.`,
        ),
      )
    }
    instance.onend = () => {
      setRecording(false)
      setInterim('')
      recognition.current = null
      stopMeter()
      if (reviewAfterStop.current) {
        reviewAfterStop.current = false
        if (rawRef.current.trim()) review(rawRef.current)
        else if (!recognitionError.current)
          setSpeechStatus(
            '말한 내용이 텍스트로 변환되지 않았습니다. 마이크와 Chrome 음성 인식을 확인해 주세요.',
          )
      } else if (!rawRef.current.trim() && !recognitionError.current) {
        setSpeechStatus('인식 결과 없이 종료됐습니다. 마이크와 Chrome 음성 인식을 확인해 주세요.')
      }
    }
    recognition.current = instance
    try {
      instance.start()
      setRecording(true)
      setSeconds(0)
      meterActive.current = true
      void startMeter()
    } catch {
      recognition.current = null
      setSpeechStatus('음성 인식을 시작하지 못했습니다. 브라우저 마이크 권한을 확인해 주세요.')
      onError(new Error('마이크를 시작하지 못했습니다. 브라우저 권한을 확인해 주세요.'))
    }
  }
  function next() {
    if (recording) {
      stop(true)
      return
    }
    if (!raw.trim()) {
      onError(new Error('아이디어를 먼저 입력해 주세요.'))
      return
    }
    review()
  }
  return (
    <section className={`input-screen ${tw('input-screen')} ${home ? 'record-home' : ''}`}>
      {home ? (
        <Brand onBell={alerts} />
      ) : (
        <Brand
          back={() => {
            stop()
            back()
          }}
        />
      )}
      {home && <p className="mt-4 text-[12px] font-bold text-[#6938ff]">아이디어 기록</p>}
      <h1 className="font-bold">
        {mode === 'voice' ? '어떤 생각이 떠올랐나요?' : '떠오른 생각을 적어보세요'}
      </h1>
      <div className={tw('mode-row')}>
        <p>{mode === 'voice' ? '편하게 적어주세요.' : '정리되지 않은 문장도 괜찮아요.'}</p>
        <div
          className={`mode-toggle ${tw('mode-toggle')} ${mode === 'voice' ? 'voice-selected' : ''}`}
          role="group"
          aria-label="입력 방식"
        >
          <button
            className={tw(mode === 'keyboard' ? 'selected' : '')}
            aria-label="키보드 입력"
            aria-pressed={mode === 'keyboard'}
            onClick={() => {
              stop()
              setMode('keyboard')
            }}
          >
            <KeyboardIcon />
          </button>
          <button
            className={tw(mode === 'voice' ? 'selected' : '')}
            aria-label="음성 입력"
            aria-pressed={mode === 'voice'}
            onClick={() => setMode('voice')}
          >
            <MicIcon size={18} />
          </button>
        </div>
      </div>
      {mode === 'keyboard' ? (
        <textarea
          key="keyboard"
          data-input-mode="keyboard"
          className={tw('idea-input')}
          aria-label="아이디어 내용"
          maxLength={10000}
          placeholder="혼자 외국어 회화를 연습할 때 대화 상대를 구하기 어려워요. AI 캐릭터와 실시간으로 대화하면서 부담 없이 연습할 수 있으면 좋겠어요."
          value={raw}
          onChange={(event) => {
            insertion.current = null
            setRaw(event.target.value)
          }}
        />
      ) : (
        <div
          key="voice"
          data-input-mode="voice"
          className={tw(`voice-panel ${raw ? 'has-text' : ''}`)}
        >
          <span className={tw('voice-caption')}>
            {recording
              ? `● 녹음 중　${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`
              : raw
                ? '음성 입력 완료'
                : '음성으로 아이디어 남기기'}
          </span>
          <textarea
            ref={voiceInput}
            className={`${tw('transcript')} w-full resize-none border-0 bg-transparent outline-none placeholder:text-[20px] placeholder:text-[#647096]`}
            aria-label="음성 입력 내용 편집"
            placeholder={'떠오른 생각을\n편하게 이야기해 주세요.'}
            maxLength={10000}
            readOnly={recording}
            value={raw}
            onChange={(event) => {
              rawRef.current = event.target.value
              setRaw(event.target.value)
              rememberSelection(event.target)
            }}
            onSelect={(event) => {
              if (!recording) rememberSelection(event.currentTarget)
            }}
          />
          {interim && <span className={tw('interim')}>{interim}</span>}
          <div
            ref={waveform}
            className={`waveform ${recording ? 'active' : ''} ${tw(`waveform ${recording ? 'active' : ''}`)}`}
            aria-hidden="true"
          >
            {Array.from({ length: 25 }, (_, i) => (
              <i key={i} style={{ height: '5px' }} />
            ))}
          </div>
          <button
            className={`mic-button ${tw('mic-button')} ${recording ? 'recording' : ''}`}
            aria-label={recording ? '녹음 중지' : '녹음 시작'}
            onClick={recording ? () => stop() : start}
          >
            {recording ? (
              <span className="stop-square" aria-hidden="true" />
            ) : (
              <MicIcon size={32} />
            )}
          </button>
          <span className={tw('voice-tip')} style={speechStatus ? { marginBottom: 0 } : undefined}>
            {recording
              ? '눌러서 녹음을 마칠 수 있어요.'
              : raw
                ? '내용을 고치거나 커서를 놓고 다시 녹음할 수 있어요.'
                : '마이크를 눌러 녹음을 시작하세요.'}
          </span>
          {speechStatus && (
            <p
              className="mt-2 max-w-[280px] self-center text-center text-xs text-[#6938ff]"
              role="status"
              aria-live="polite"
            >
              {speechStatus}
            </p>
          )}
        </div>
      )}
      <div className={`bottom-actions ${tw('bottom-actions')}`}>
        <Button
          // 구조화 버튼은 입력이 비어 있거나 AI가 정리하는 동안 누를 수 없다 (녹음 시작·녹음 마치기 버튼은 그대로 눌린다)
          disabled={busy || (!recording && !(mode === 'voice' && !raw) && !raw.trim())}
          onClick={mode === 'voice' && !raw && !recording ? start : next}
        >
          {busy
            ? '정리하는 중…'
            : mode === 'voice' && !raw && !recording
              ? '녹음 시작'
              : recording
                ? '녹음 마치고 확인'
                : '구조화하기'}
        </Button>
      </div>
      {home && go && (
        <BottomNav
          current="home"
          go={(page) => {
            stop()
            go(page)
          }}
        />
      )}
    </section>
  )
}
