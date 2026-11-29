import { tw } from './tailwindStyles'
import { useEffect, useRef, useState } from 'react'
import { getMe, logout, updateNickname, type User } from './api/auth'
import { authStore, ApiError } from './api/client'
import {
  createIdea,
  deleteIdea,
  evaluateIdea,
  getIdea,
  getIdeas,
  markIdeaChecked,
  setIdeaFavorite,
  structureIdea,
  updateIdea,
  updateWeights,
  type Evaluation,
  type Idea,
  type IdeaFields,
  type ScoreType,
} from './api/ideas'
import ErrorBanner, { errorText } from './components/ErrorBanner'
import {
  ChangeModal,
  DocumentModal,
  EditModal,
  RawTextModal,
  SummaryModal,
  WeightsModal,
  WeightsPicker,
} from './components/IdeaModals'
import { Button, Modal } from './components/ui'
import AuthPage from './pages/AuthPage'
import DetailPage from './pages/DetailPage'
import InputPage from './pages/InputPage'
import LeaderboardPage from './pages/LeaderboardPage'
import MyIdeasPage, { type MyIdeasView } from './pages/MyIdeasPage'
import ResultPage from './pages/ResultPage'
import ReviewPage from './pages/ReviewPage'
import SettingsPage from './pages/SettingsPage'
import WelcomePage from './pages/WelcomePage'

type Page =
  | 'welcome'
  | 'login'
  | 'signup'
  | 'home'
  | 'leaderboard'
  | 'mine'
  | 'input'
  | 'review'
  | 'result'
  | 'detail'
  | 'settings'
type Overlay =
  | 'weights-picker'
  | 'weights'
  | 'edit'
  | 'raw-text'
  | 'delete'
  | 'document'
  | 'changes'
  | 'summary'
  | null
const emptyFields: IdeaFields = {
  title: '',
  target: '',
  problem: '',
  solution: '',
  expectation: '',
}

export default function App() {
  const [page, setPage] = useState<Page>(authStore.get() ? 'home' : 'welcome')
  const [user, setUser] = useState<User | null>(null),
    [selected, setSelected] = useState<Idea | null>(null)
  const [raw, setRaw] = useState(''),
    [fields, setFields] = useState<IdeaFields>({ ...emptyFields })
  const [busy, setBusy] = useState(false),
    [structuring, setStructuring] = useState(false),
    [error, setError] = useState(''),
    [overlay, setOverlay] = useState<Overlay>(null)
  const [weightTargets, setWeightTargets] = useState<Idea[]>([])
  const [detailOrigin, setDetailOrigin] = useState<'leaderboard' | 'mine'>('mine')
  const [myIdeasView, setMyIdeasView] = useState<MyIdeasView>('list')
  const [document, setDocument] = useState<{
    reference: Evaluation['references'][number]
    evaluation: Evaluation
  } | null>(null)
  const [changes, setChanges] = useState<Idea[]>([])
  // 마지막으로 구조화에 성공한 원문. 같은 글로 다시 누르면 AI를 부르지 않는다
  const structuredText = useRef('')
  function fail(cause: unknown) {
    setError(errorText(cause))
    if (cause instanceof ApiError && cause.status === 401) {
      authStore.clear()
      setOverlay(null)
      setPage('login')
    }
  }
  function navigate(next: Page) {
    setError('')
    setPage(next)
  }
  useEffect(() => {
    if (!authStore.get()) return
    let active = true
    getMe()
      .then((me) => {
        if (active) {
          setUser(me)
          setPage('home')
        }
      })
      .catch((error) => {
        if (active) fail(error)
      })
    return () => {
      active = false
    }
  }, [])
  useEffect(() => {
    if (
      !selected ||
      !['result', 'detail'].includes(page) ||
      !['QUEUED', 'RUNNING'].includes(selected.evaluationStatus)
    )
      return
    const timer = window.setInterval(() => getIdea(selected.id).then(setSelected).catch(fail), 3000)
    return () => clearInterval(timer)
  }, [selected?.id, selected?.evaluationStatus, page])
  function open(idea: Idea, next: Page = 'detail') {
    setSelected(idea)
    setDetailOrigin(page === 'leaderboard' ? 'leaderboard' : 'mine')
    navigate(next)
    getIdea(idea.id).then(setSelected).catch(fail)
  }
  function startIdea() {
    setRaw('')
    setFields({ ...emptyFields })
    structuredText.current = ''
    navigate('input')
  }
  async function beginReview() {
    const text = raw.trim()
    // 글을 바꾸지 않았으면 이미 받은 결과와 사용자가 고친 내용을 그대로 쓴다
    if (text === structuredText.current) {
      navigate('review')
      return
    }
    setStructuring(true)
    setError('')
    try {
      const result = await structureIdea(text)
      setFields({
        title: result.title ?? '',
        target: result.target,
        problem: result.problem,
        solution: result.solution,
        expectation: result.expectation,
      })
      structuredText.current = text
      navigate('review')
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) {
        fail(cause)
        return
      }
      // AI가 바쁘거나(E006) 너무 빨리 다시 눌렀을 때(I006) 등은 직접 채우도록 원문을 문제 칸에 넣고 넘어간다
      if (structuredText.current) {
        structuredText.current = ''
        setFields({ ...emptyFields, problem: text.slice(0, 5000) })
      } else setFields((old) => ({ ...old, problem: old.problem || text.slice(0, 5000) }))
      navigate('review')
      const code = cause instanceof ApiError ? ` (${cause.code})` : ''
      setError(
        `자동 정리를 하지 못했어요${code}. 네 항목을 직접 채워 주세요.${text.length > 5000 ? ' 문제 칸에는 앞 5000자만 들어갔고 원문 전체는 저장할 때 함께 보관돼요.' : ''}`,
      )
    } finally {
      setStructuring(false)
    }
  }
  async function saveIdea() {
    setBusy(true)
    setError('')
    try {
      const idea = await createIdea(fields, raw)
      let evaluateError: unknown = null
      if (idea.status === 'ACTIVE') {
        // 네 칸이 다 찬 아이디어는 저장하자마자 평가를 요청해 바로 평가 중 화면을 띄운다
        try {
          const result = await evaluateIdea(idea.id)
          setSelected({ ...result.idea, evaluationStatus: result.status })
        } catch (cause) {
          evaluateError = cause
          setSelected(await getIdea(idea.id).catch(() => idea))
        }
      } else {
        // 빈 칸이 있으면 보류(HOLD)로 저장되고 평가하지 않는다
        setSelected(await getIdea(idea.id).catch(() => idea))
      }
      setRaw('')
      setFields({ ...emptyFields })
      structuredText.current = ''
      navigate('result')
      if (evaluateError instanceof ApiError && evaluateError.status === 401) fail(evaluateError)
      else if (evaluateError) {
        const code = evaluateError instanceof ApiError ? ` (${evaluateError.code})` : ''
        setError(`저장은 됐지만 평가를 요청하지 못했어요${code}. 아래 버튼으로 다시 요청해 주세요.`)
      }
    } catch (cause) {
      fail(cause)
    } finally {
      setBusy(false)
    }
  }
  async function evaluate() {
    if (!selected) return
    setBusy(true)
    setError('')
    try {
      const result = await evaluateIdea(selected.id)
      setSelected({ ...result.idea, evaluationStatus: result.status })
    } catch (cause) {
      if (cause instanceof ApiError && cause.code === 'E007')
        setError(
          '이 아이디어는 오늘 이미 평가했어요. 내용을 수정하면 다시 평가할 수 있어요. (E007)',
        )
      else if (cause instanceof ApiError && cause.code === 'E008')
        setError('재평가 대기 시간이에요. 잠시 후 다시 요청해 주세요. (E008)')
      else fail(cause)
    } finally {
      setBusy(false)
    }
  }
  async function check() {
    if (!selected) return
    try {
      setSelected(await markIdeaChecked(selected.id))
    } catch (cause) {
      fail(cause)
    }
  }
  async function evaluateAfterStructureChange(
    saved: Idea,
    changes: Partial<IdeaFields> & { rawText?: string },
  ) {
    if (
      saved.status !== 'ACTIVE' ||
      !(['problem', 'target', 'solution', 'expectation'] as const).some(
        (field) => changes[field] !== undefined,
      )
    )
      return
    try {
      const result = await evaluateIdea(saved.id)
      setSelected((old) =>
        old?.id === saved.id ? { ...result.idea, evaluationStatus: result.status } : old,
      )
    } catch (cause) {
      // 자동 평가가 먼저 완료됐거나 공백만 수정해 내용 변화가 없으면 이미 평가한 상태일 수 있다.
      if (cause instanceof ApiError && cause.code === 'E007') {
        getIdea(saved.id)
          .then((idea) => setSelected((old) => (old?.id === idea.id ? idea : old)))
          .catch(fail)
      } else if (cause instanceof ApiError && cause.status === 401) fail(cause)
      else
        setError(
          `수정은 저장됐지만 재평가를 요청하지 못했어요. 상세에서 다시 눌러 주세요. ${errorText(cause)}`,
        )
    }
  }
  async function saveEdit(next: Partial<IdeaFields>) {
    if (!selected) return
    setBusy(true)
    setError('')
    try {
      const saved = await updateIdea(selected.id, next)
      const titleOnly = next.title !== undefined && Object.keys(next).length === 1
      const latest = titleOnly ? saved : await getIdea(saved.id).catch(() => saved)
      setSelected(latest)
      setOverlay(null)
      await evaluateAfterStructureChange(latest, next)
    } catch (cause) {
      if (cause instanceof ApiError && cause.code === 'I005') {
        // 평가 중이라 거절됨: 모달을 닫아 안내가 보이게 하고, 평가 중 상태를 받아 자동 새로고침을 시작한다
        setOverlay(null)
        getIdea(selected.id)
          .then(setSelected)
          .catch(() => undefined)
      }
      fail(cause)
    } finally {
      setBusy(false)
    }
  }
  async function saveRawText(next: Partial<IdeaFields> & { rawText?: string }) {
    if (!selected) return
    setBusy(true)
    setError('')
    try {
      const saved = await updateIdea(selected.id, next)
      setSelected(saved)
      setOverlay(null)
      await evaluateAfterStructureChange(saved, next)
    } catch (cause) {
      fail(cause)
      if (cause instanceof ApiError && cause.code === 'I005')
        setError('평가가 끝난 후 원문을 수정할 수 있어요. (I005)')
      throw cause
    } finally {
      setBusy(false)
    }
  }
  async function toggleFavorite() {
    if (!selected) return
    setBusy(true)
    try {
      const saved = await setIdeaFavorite(selected.id, !selected.favorite)
      setSelected(saved)
    } catch (cause) {
      fail(cause)
    } finally {
      setBusy(false)
    }
  }
  async function removeIdea() {
    if (!selected) return
    setBusy(true)
    setError('')
    try {
      await deleteIdea(selected.id)
      setSelected(null)
      setOverlay(null)
      navigate('mine')
    } catch (cause) {
      if (cause instanceof ApiError && cause.code === 'I005') {
        setOverlay(null)
        setError('평가가 끝난 뒤 삭제할 수 있어요. (I005)')
        getIdea(selected.id)
          .then(setSelected)
          .catch(() => undefined)
      } else fail(cause)
    } finally {
      setBusy(false)
    }
  }
  async function saveWeights(next: Record<ScoreType, number>) {
    if (!weightTargets.length) return
    setBusy(true)
    setError('')
    try {
      const failures: string[] = []
      const failedIds: number[] = []
      for (const target of weightTargets) {
        try {
          const idea = await updateWeights(target.id, next)
          setSelected((old) => (old?.id === idea.id ? idea : old))
        } catch (cause) {
          failedIds.push(target.id)
          failures.push(`${target.title || `#${target.id}`}: ${errorText(cause)}`)
        }
      }
      if (failures.length) {
        setError(`${failures.length}개 아이디어에 저장하지 못했어요. ${failures.join(' · ')}`)
        setWeightTargets((old) => old.filter((target) => failedIds.includes(target.id)))
      } else setOverlay(null)
    } finally {
      setBusy(false)
    }
  }
  async function showChanges() {
    try {
      const [active, hold] = await Promise.all([getIdeas('ACTIVE'), getIdeas('HOLD')])
      setChanges([...active.items, ...hold.items])
      setOverlay('changes')
    } catch (cause) {
      fail(cause)
    }
  }
  // 실패는 설정 화면의 수정 창에 보여 주고, 로그인이 풀린 경우만 로그인 화면으로 보낸다
  async function rename(nickname: string) {
    try {
      setUser(await updateNickname(nickname))
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) fail(cause)
      throw cause
    }
  }
  async function signOut() {
    setBusy(true)
    try {
      await logout()
      setUser(null)
      setSelected(null)
      setOverlay(null)
      navigate('welcome')
    } catch (cause) {
      fail(cause)
    } finally {
      setBusy(false)
    }
  }
  const weightSettings = (idea?: Idea) => {
    setWeightTargets(idea ? [idea] : [])
    setOverlay(idea ? 'weights' : 'weights-picker')
  }

  return (
    <main className={tw('app-shell')} data-page={page}>
      <div className={tw('app-card')}>
        {page === 'welcome' && <WelcomePage go={navigate} />}
        {(page === 'login' || page === 'signup') && (
          <AuthPage
            key={page}
            kind={page}
            back={() => navigate('welcome')}
            switchTo={() => navigate(page === 'login' ? 'signup' : 'login')}
            onSuccess={(me) => {
              setUser(me)
              navigate('home')
            }}
            onError={fail}
          />
        )}
        {page === 'home' && (
          <InputPage
            raw={raw}
            setRaw={setRaw}
            back={() => navigate('leaderboard')}
            review={() => void beginReview()}
            busy={structuring}
            onError={fail}
            home
            go={navigate}
            alerts={() => void showChanges()}
          />
        )}
        {page === 'leaderboard' && (
          <LeaderboardPage
            view="leaderboard"
            open={(idea) => open(idea)}
            create={startIdea}
            settings={() => weightSettings()}
            account={() => navigate('settings')}
            alerts={() => void showChanges()}
            go={navigate}
            onError={fail}
          />
        )}
        {page === 'mine' && (
          <MyIdeasPage
            open={(idea) => open(idea)}
            create={startIdea}
            alerts={() => void showChanges()}
            go={navigate}
            onError={fail}
            viewMode={myIdeasView}
            setViewMode={setMyIdeasView}
          />
        )}
        {page === 'settings' && (
          <SettingsPage
            user={user}
            go={navigate}
            logout={() => void signOut()}
            rename={rename}
            busy={busy}
          />
        )}
        {page === 'input' && (
          <InputPage
            raw={raw}
            setRaw={setRaw}
            back={() => navigate('home')}
            review={() => void beginReview()}
            busy={structuring}
            onError={fail}
          />
        )}
        {page === 'review' && (
          <ReviewPage
            raw={raw}
            fields={fields}
            setFields={setFields}
            back={() => navigate('input')}
            save={() => void saveIdea()}
            busy={busy}
          />
        )}
        {page === 'result' && selected && (
          <ResultPage
            idea={selected}
            back={() => navigate('mine')}
            openDetail={() => {
              setDetailOrigin('mine')
              navigate('detail')
            }}
            evaluate={() => void evaluate()}
            busy={busy}
          />
        )}
        {page === 'detail' && selected && (
          <DetailPage
            idea={selected}
            back={() => navigate(detailOrigin)}
            edit={() => setOverlay('edit')}
            editRaw={() => setOverlay('raw-text')}
            remove={() => setOverlay('delete')}
            toggleFavorite={() => void toggleFavorite()}
            settings={() => weightSettings(selected)}
            reevaluate={() => void evaluate()}
            busy={busy}
            summary={() => setOverlay('summary')}
            document={(reference, evaluation) => {
              setDocument({ reference, evaluation })
              setOverlay('document')
            }}
            check={() => void check()}
            onError={fail}
          />
        )}
        {overlay === 'weights-picker' && (
          <WeightsPicker
            close={() => setOverlay(null)}
            choose={(ideas) => {
              setWeightTargets(ideas)
              setOverlay('weights')
            }}
            onError={fail}
          />
        )}
        {overlay === 'weights' && weightTargets.length > 0 && (
          <WeightsModal
            idea={weightTargets[0]}
            count={weightTargets.length}
            close={() => setOverlay(null)}
            save={(next) => void saveWeights(next)}
            busy={busy}
          />
        )}
        {overlay === 'edit' && selected && (
          <EditModal
            key={selected.id}
            idea={selected}
            close={() => setOverlay(null)}
            save={(next) => void saveEdit(next)}
            busy={busy}
          />
        )}
        {overlay === 'raw-text' && selected && (
          <RawTextModal
            key={selected.id}
            idea={selected}
            close={() => setOverlay(null)}
            save={saveRawText}
            structure={structureIdea}
            busy={busy}
            readOnly={
              selected.evaluationStatus === 'QUEUED' || selected.evaluationStatus === 'RUNNING'
            }
          />
        )}
        {overlay === 'delete' && selected && (
          <Modal title="아이디어 삭제" close={() => setOverlay(null)} centered>
            <h2 className="font-bold">이 아이디어를 삭제할까요?</h2>
            <p className="mt-3 text-sm leading-relaxed text-[#647096]">
              {selected.title || '이 아이디어'}와 점수, 평가 이력, 근거 자료가 영구 삭제돼요.
            </p>
            <div className="mt-5 grid grid-cols-2 gap-2">
              <Button secondary disabled={busy} onClick={() => setOverlay(null)}>
                취소
              </Button>
              <button
                type="button"
                className="rounded-xl bg-[#e54852] px-4 py-2.5 text-sm font-bold text-white transition-colors hover:bg-[#ce3843] disabled:opacity-50"
                disabled={busy}
                onClick={() => void removeIdea()}
              >
                {busy ? '삭제 중…' : '삭제'}
              </button>
            </div>
          </Modal>
        )}
        {overlay === 'document' && document && (
          <DocumentModal {...document} close={() => setOverlay(null)} />
        )}
        {overlay === 'summary' && selected && (
          <SummaryModal idea={selected} close={() => setOverlay(null)} />
        )}
        {overlay === 'changes' && (
          <ChangeModal
            ideas={changes}
            close={() => setOverlay(null)}
            open={(idea) => {
              setOverlay(null)
              open(idea)
            }}
          />
        )}
        <ErrorBanner message={error} close={() => setError('')} />
      </div>
    </main>
  )
}
