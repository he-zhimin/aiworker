import * as THREE from 'three'
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'

/**
 * 登录页「数字员工」实时 3D 场景：加载真实 glTF 数字人资产（默认走 RPM 半身像）。
 *
 * 设计约束：
 * - 资产放 public/models/，本模块只被登录页动态 import，不进主包；
 * - 缩放/取景全部由资产包围盒自适应推导，换模型只需替换同名 .glb，无需改代码；
 * - 动画走 AnimationMixer / transform，配合 prefers-reduced-motion 降级为静态帧；
 * - 透明背景（alpha），融入登录页左侧深蓝品牌面板；
 * - 资产失败时回调 onError，由组件回退静态剪影，不阻塞登录。
 *
 * 换资产注意事项：
 * - 推荐 Ready Player Me 导出的 .glb：自带 PBR 贴图、骨骼与 ARKit 表情 morph target，
 *   其中 `idle_eyes` 这类眼睑待机动画会被自动识别并播放（自然眨眼）；
 * - 若导出时启用 Draco 压缩，需要额外接入 DRACOLoader，否则会加载失败。
 */

export interface DigitalEmployeeSceneHandle {
  dispose(): void
}

export interface DigitalEmployeeSceneOptions {
  reducedMotion?: boolean
  /** 模型地址，默认 `${BASE_URL}models/digital-employee.glb` */
  modelUrl?: string
  /** 任意失败（网络/解析/无网格）时回调，用于组件回退静态剪影 */
  onError?: (err: unknown) => void
}

/* ── 构图参数（世界单位；模型按包围盒归一化后再摆放） ── */
const MODEL_HEIGHT = 1.0 // 归一化后身体高度
const FOCUS_Y = 1.0 // 相机注视高度
const BUST_Y_OFF = -0.07 // 人物相对画面中心微下移：把半身像的胸口切面压到画幅底边附近
const CAM_FOV = 30
const FRAME_PAD = 1.15 // 取景留白系数，>1 才有呼吸空间
const CAM_X = 0.0
const CAM_Y_OFF = 0.03
const LOOK_Y_OFF = 0.0
const POSE_YAW = 0.22 // 基础四分之三转身（资产默认朝 +Z）
const APPEAR_SECONDS = 0.7

/** 手腕/手指骨骼名（RPM 与 Mixamo 命名一致） */
const HAND_BONE_RE = /^(Left|Right)(Hand|HandIndex|HandMiddle|HandRing|HandPinky|HandThumb)/

/** canvas 径向渐变纹理（粒子 / 光晕） */
const radialTexture = (stops: Array<[number, string]>): THREE.CanvasTexture => {
  const c = document.createElement('canvas')
  c.width = c.height = 128
  const ctx = c.getContext('2d')!
  const grad = ctx.createRadialGradient(64, 64, 0, 64, 64, 64)
  for (const [offset, color] of stops) grad.addColorStop(offset, color)
  ctx.fillStyle = grad
  ctx.fillRect(0, 0, 128, 128)
  const tex = new THREE.CanvasTexture(c)
  tex.colorSpace = THREE.SRGBColorSpace
  return tex
}

/**
 * 测量"身体"包围盒（模型局部空间），跳过主权重落在手部骨骼上的顶点。
 *
 * RPM 半身像（halfbody）没有手臂骨：双手挂在 T-pose 手臂末端悬空，
 * 直接量整网格宽度会是身高的 3 倍以上，取景会完全失真。
 */
const measureBodyBox = (model: THREE.Object3D): THREE.Box3 => {
  const box = new THREE.Box3()
  const p = new THREE.Vector3()
  const rootInv = new THREE.Matrix4().copy(model.matrixWorld).invert()
  model.traverse((obj) => {
    const mesh = obj as THREE.SkinnedMesh
    if (!mesh.isMesh) return
    const pos = mesh.geometry.attributes.position as THREE.BufferAttribute | undefined
    if (!pos) return

    let handJoints: Set<number> | null = null
    const skinIndex = mesh.geometry.attributes.skinIndex as THREE.BufferAttribute | undefined
    const skinWeight = mesh.geometry.attributes.skinWeight as THREE.BufferAttribute | undefined
    if (mesh.isSkinnedMesh && skinIndex && skinWeight) {
      const set = new Set<number>()
      mesh.skeleton.bones.forEach((bone, i) => {
        if (HAND_BONE_RE.test(bone.name)) set.add(i)
      })
      if (set.size) handJoints = set
    }

    for (let i = 0; i < pos.count; i++) {
      if (handJoints) {
        // 用"手部骨骼权重之和"而不是"主权重"：腕部过渡顶点是混合权重
        // （例如 Spine 0.4 + Hand 0.3），只看主权重会把它们当成身体留下，
        // 包围盒宽度就会停在 1.47 而不是真实的 0.23。
        let handW = 0
        for (let c = 0; c < 4; c++) {
          if (handJoints.has(skinIndex!.getComponent(i, c))) handW += skinWeight!.getComponent(i, c)
        }
        if (handW >= 0.1) continue
      }
      p.fromBufferAttribute(pos, i).applyMatrix4(mesh.matrixWorld).applyMatrix4(rootInv)
      box.expandByPoint(p)
    }
  })
  return box
}

export function createDigitalEmployeeScene(
  container: HTMLElement,
  options: DigitalEmployeeSceneOptions = {},
): DigitalEmployeeSceneHandle {
  const reducedMotion = options.reducedMotion === true
  const modelUrl = options.modelUrl ?? `${import.meta.env.BASE_URL}models/digital-employee.glb`
  const disposables: Array<{ dispose(): void }> = []
  const track = <T extends { dispose(): void }>(x: T): T => {
    disposables.push(x)
    return x
  }

  /* ── 渲染器 ── */
  const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true })
  renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2))
  renderer.setSize(container.clientWidth || 320, container.clientHeight || 400)
  renderer.outputColorSpace = THREE.SRGBColorSpace
  renderer.toneMapping = THREE.NeutralToneMapping
  renderer.toneMappingExposure = 1.0
  renderer.shadowMap.enabled = true
  renderer.shadowMap.type = THREE.PCFShadowMap
  const canvas = renderer.domElement
  canvas.style.display = 'block'
  canvas.style.width = '100%'
  canvas.style.height = '100%'
  container.appendChild(canvas)

  const scene = new THREE.Scene()
  const camera = new THREE.PerspectiveCamera(
    CAM_FOV,
    (container.clientWidth || 320) / (container.clientHeight || 400),
    0.05,
    50,
  )

  /* ── 环境反射（室内 IBL：真实资产的皮肤/布料质感主要靠它，别调太低） ── */
  const pmrem = new THREE.PMREMGenerator(renderer)
  const roomScene = new RoomEnvironment()
  const envRT = pmrem.fromScene(roomScene, 0.02)
  scene.environment = envRT.texture
  scene.environmentIntensity = 0.5
  roomScene.traverse((obj) => {
    const mesh = obj as THREE.Mesh
    if (mesh.geometry) mesh.geometry.dispose()
  })
  disposables.push(envRT, pmrem)

  /* ── 灯光 ──
     真实资产自带 baseColor/normal 贴图，和程序化材质比"更能吃光"：
     这里整体压低强度并给主光偏暖，避免人脸被冲成惨白、衬衫糊成一片。
     蓝色轮廓光负责把人物从深蓝品牌底上剥离。 */
  scene.add(new THREE.HemisphereLight(0xcfe2ff, 0x14224a, 0.18))

  const key = new THREE.DirectionalLight(0xfff0dd, 1.1)
  key.position.set(-1.6, 2.4, 2.6)
  key.castShadow = true
  key.shadow.mapSize.set(2048, 2048)
  key.shadow.camera.left = -0.9
  key.shadow.camera.right = 0.9
  key.shadow.camera.top = 1.9
  key.shadow.camera.bottom = 0.1
  key.shadow.camera.near = 0.2
  key.shadow.camera.far = 8
  key.shadow.bias = -0.0005
  key.shadow.normalBias = 0.015
  key.shadow.radius = 3
  scene.add(key)

  const fill = new THREE.DirectionalLight(0xcfe0ff, 0.35)
  fill.position.set(2.4, 1.0, 1.8)
  scene.add(fill)

  // 轮廓光调强：它负责把人物边缘从深蓝底上"剥"出来，
// 太弱会让形象看起来像一张贴在背景上的图片
  const rim = new THREE.DirectionalLight(0x8ab6ff, 2.1)
  rim.position.set(-1.4, 2.0, -2.6)
  scene.add(rim)

  const rimLow = new THREE.DirectionalLight(0x3b6fe0, 0.35)
  rimLow.position.set(1.4, 0.6, -2.2)
  scene.add(rimLow)

  const top = new THREE.DirectionalLight(0xffffff, 0.22)
  top.position.set(0.3, 4, 0.5)
  scene.add(top)

  /* ── 模型挂载点：指针视差只转 pivot，不影响全息光环 ── */
  const pivot = new THREE.Group()
  scene.add(pivot)

  /* ═══════════════════════════════════════════════════════════════
     全息氛围：扫描环 + 轨道 + 流星 + 粒子 + 背光
     ═══════════════════════════════════════════════════════════════ */
  const holo = new THREE.Group()
  scene.add(holo)

  const ringMat = track(
    new THREE.MeshBasicMaterial({
      color: 0x7db4ff,
      transparent: true,
      opacity: 0.55,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    }),
  )
  const beadMat = track(
    new THREE.MeshBasicMaterial({
      color: 0xd6e9ff,
      transparent: true,
      opacity: 0.95,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    }),
  )

  // 扫描环一律压在人脸以下（胸口/领口），否则一道亮线横穿嘴唇非常影响观感
  const ring1 = new THREE.Group()
  ring1.position.set(0, FOCUS_Y - 0.34, 0)
  ring1.rotation.x = THREE.MathUtils.degToRad(78)
  ring1.add(new THREE.Mesh(track(new THREE.TorusGeometry(0.42, 0.0032, 10, 128)), ringMat))
  ;[0, 2.1, 4.2].forEach((a) => {
    const bead = new THREE.Mesh(track(new THREE.SphereGeometry(0.0045, 8, 6)), beadMat)
    bead.position.set(Math.cos(a) * 0.42, Math.sin(a) * 0.42, 0)
    ring1.add(bead)
  })
  holo.add(ring1)

  const ring2 = new THREE.Group()
  ring2.position.set(0, FOCUS_Y - 0.5, 0)
  ring2.rotation.x = THREE.MathUtils.degToRad(71)
  ring2.add(new THREE.Mesh(track(new THREE.TorusGeometry(0.5, 0.0026, 10, 128)), ringMat))
  ;[1.2, 3.5].forEach((a) => {
    const bead = new THREE.Mesh(track(new THREE.SphereGeometry(0.004, 8, 6)), beadMat)
    bead.position.set(Math.cos(a) * 0.5, Math.sin(a) * 0.5, 0)
    ring2.add(bead)
  })
  holo.add(ring2)

  // 大轨道环整体退到人物身后（z 负向），让它的前弧从脑后/肩后绕过，不要挡脸
  const orbit = new THREE.Group()
  orbit.position.set(0, FOCUS_Y + 0.05, -0.55)
  orbit.rotation.set(THREE.MathUtils.degToRad(62), 0, 0.2)
  orbit.add(new THREE.Mesh(track(new THREE.TorusGeometry(0.66, 0.0024, 8, 160)), ringMat))
  const comet = new THREE.Mesh(track(new THREE.SphereGeometry(0.008, 10, 8)), beadMat)
  comet.position.set(0.66, 0, 0)
  orbit.add(comet)
  holo.add(orbit)

  // 漂浮粒子：范围贴合取景框（可见高度 ≈ MODEL_HEIGHT * FRAME_PAD）
  const P_COUNT = 90
  const pPos = new Float32Array(P_COUNT * 3)
  const pVel = new Float32Array(P_COUNT)
  const pMinY = FOCUS_Y - MODEL_HEIGHT * 0.62
  const pMaxY = FOCUS_Y + MODEL_HEIGHT * 0.68
  const resetParticle = (i: number) => {
    const a = Math.random() * Math.PI * 2
    const r = 0.28 + Math.random() * 0.5
    pPos[i * 3] = Math.cos(a) * r
    pPos[i * 3 + 1] = pMinY + Math.random() * (pMaxY - pMinY)
    pPos[i * 3 + 2] = Math.sin(a) * r
    pVel[i] = 0.02 + Math.random() * 0.05
  }
  for (let i = 0; i < P_COUNT; i++) resetParticle(i)
  const pGeo = track(new THREE.BufferGeometry())
  pGeo.setAttribute('position', new THREE.Float32BufferAttribute(pPos, 3))
  const pTex = radialTexture([
    [0, 'rgba(220,238,255,1)'],
    [0.35, 'rgba(155,198,255,0.55)'],
    [1, 'rgba(155,198,255,0)'],
  ])
  disposables.push(pTex)
  const particles = new THREE.Points(
    pGeo,
    track(
      new THREE.PointsMaterial({
        size: 0.012,
        map: pTex,
        transparent: true,
        opacity: 0.8,
        depthWrite: false,
        blending: THREE.AdditiveBlending,
        sizeAttenuation: true,
      }),
    ),
  )
  scene.add(particles)

  // 背光：在深蓝底上把人物轮廓托出来
  const glowTex = radialTexture([
    [0, 'rgba(150,195,255,0.55)'],
    [0.5, 'rgba(77,148,255,0.18)'],
    [1, 'rgba(77,148,255,0)'],
  ])
  disposables.push(glowTex)
  const backdrop = new THREE.Sprite(
    track(new THREE.SpriteMaterial({ map: glowTex, transparent: true, opacity: 0.75, depthWrite: false })),
  )
  backdrop.scale.setScalar(1.5)
  backdrop.position.set(0, FOCUS_Y, -0.32)
  scene.add(backdrop)

  /* ═══════════════════════════════════════════════════════════════
     资产加载 + 自适应取景
     ═══════════════════════════════════════════════════════════════ */
  let model: THREE.Object3D | null = null
  let bodyWidth = MODEL_HEIGHT * 0.5 // 归一化后的身体宽度，供取景用
  let mixer: THREE.AnimationMixer | null = null
  let appearT = 0

  /* ── 眨眼 ──
     RPM 资产自带的动画完全不驱动 morph target（`idle_eyes` 只是头/颈/脊柱的微动），
     也就是说不写这段，这张脸永远不会眨眼睛——看起来就会像一张贴上去的照片。 */
  let setBlink: (v: number) => void = () => {}
  const BLINK_CLOSE = 0.07
  const BLINK_HOLD = 0.035
  const BLINK_OPEN = 0.12
  const BLINK_TOTAL = BLINK_CLOSE + BLINK_HOLD + BLINK_OPEN
  // 调度与推进必须用同一个时钟：dt 被 Math.min(dt, 0.05) 钳过，
// 若拿未钳的 elapsed 调度、拿钳过的 dt 推进，掉一帧就会让调度跑在前面，
// 眨眼几乎一直停在"闭到一半"的状态。
  let blinkClock = 0
  let nextBlink = 1.4 + Math.random() * 2.2
  let blinkT = -1

  const updateBlink = (dt: number) => {
    blinkClock += dt
    if (blinkT < 0 && blinkClock > nextBlink) blinkT = 0
    if (blinkT >= 0) {
      blinkT += dt
      if (blinkT >= BLINK_TOTAL) {
        blinkT = -1
        // 偶尔连眨两下，比等间隔单眨自然
        nextBlink = blinkClock + (Math.random() < 0.22 ? 0.24 : 1.9 + Math.random() * 3.2)
      }
    }
    let k = 0
    if (blinkT >= 0) {
      if (blinkT < BLINK_CLOSE) k = blinkT / BLINK_CLOSE
      else if (blinkT < BLINK_CLOSE + BLINK_HOLD) k = 1
      else k = 1 - (blinkT - BLINK_CLOSE - BLINK_HOLD) / BLINK_OPEN
    }
    setBlink(k < 0 ? 0 : k > 1 ? 1 : k)
  }

  const fitDistance = (aspect: number) => {
    const halfTan = Math.tan(THREE.MathUtils.degToRad(CAM_FOV * 0.5))
    const visH = MODEL_HEIGHT * FRAME_PAD
    const dH = (visH * 0.5) / halfTan
    const dW = (bodyWidth * FRAME_PAD * 0.5) / (halfTan * Math.max(aspect, 0.05))
    return Math.max(dH, dW)
  }

  const placeCamera = () => {
    camera.position.set(CAM_X, FOCUS_Y + CAM_Y_OFF, fitDistance(camera.aspect))
    camera.lookAt(0, FOCUS_Y + LOOK_Y_OFF, 0)
    camera.updateProjectionMatrix()
  }
  placeCamera()

  /** 基准姿态：与动画路径 t=0 的状态一致，保证降级用户和普通用户看到同一朝向 */
  const applyBasePose = () => {
    pivot.scale.setScalar(1)
    pivot.position.set(0, 0, 0)
    pivot.rotation.set(0, POSE_YAW, 0)
  }

  const onLoad = (gltf: { scene: THREE.Object3D; animations: THREE.AnimationClip[] }) => {
    const root = gltf.scene
    root.updateWorldMatrix(true, true)

    const fullBox = new THREE.Box3().setFromObject(root)
    const bodyBox = measureBodyBox(root)
    if (bodyBox.isEmpty()) throw new Error('模型不含可测量的网格')

    const fullSize = fullBox.getSize(new THREE.Vector3())
    const bodySize = bodyBox.getSize(new THREE.Vector3())
    const bodyCenter = bodyBox.getCenter(new THREE.Vector3())

    // RPM 半身像：手臂骨缺失、双手悬空在 T-pose 末端 → 收起双手，否则画面里会漂着两只手。
    // 判据是"整网格明显比身高宽得多"，全身模型（含 T-pose）不会命中。
    if (fullSize.x > fullSize.y * 1.5) {
      for (const name of ['LeftHand', 'RightHand']) {
        const bone = root.getObjectByName(name)
        if (bone) {
          bone.scale.setScalar(0)
          bone.position.set(0, 0, -0.06)
        }
      }
    }

    // 归一化：身体高度 → MODEL_HEIGHT，包围盒中心 → (0, FOCUS_Y + BUST_Y_OFF, 0)
    const s = MODEL_HEIGHT / Math.max(bodySize.y, 1e-6)
    root.scale.setScalar(s)
    root.position.set(-bodyCenter.x * s, FOCUS_Y + BUST_Y_OFF - bodyCenter.y * s, -bodyCenter.z * s)
    bodyWidth = bodySize.x * s

    root.traverse((obj) => {
      const mesh = obj as THREE.Mesh
      if (!mesh.isMesh) return
      obj.castShadow = true
      obj.receiveShadow = true
      // 蒙皮网格按 bind pose 做视锥剔除会被误裁剪
      if ((obj as THREE.SkinnedMesh).isSkinnedMesh) obj.frustumCulled = false

      // 接管眨眼 morph（ARKit 命名：eyeBlinkLeft / eyeBlinkRight / eyesClosed）
      const dict = mesh.morphTargetDictionary
      const influences = mesh.morphTargetInfluences
      if (dict && influences) {
        const pairs: Array<[string, number]> = []
        for (const name of ['eyeBlinkLeft', 'eyeBlinkRight', 'eyesClosed']) {
          const idx = dict[name]
          if (idx !== undefined) pairs.push([name, idx])
        }
        // 优先用左右眼独立通道，视觉上更自然；没有就退回 eyesClosed
        const usable = pairs.filter(([n]) => n !== 'eyesClosed')
        const target = usable.length ? usable : pairs
        if (target.length) {
          setBlink = (v) => {
            for (const [, idx] of target) influences[idx] = v
          }
        }
      }
    })

    pivot.add(root)
    model = root
    placeCamera()

    // 动画：优先身体待机（若资产自带），眼睑待机提供自然眨眼
    const bodyIdle = gltf.animations.find((c) => /idle|breath|stand/i.test(c.name) && !/eye/i.test(c.name))
    const eyeIdle = gltf.animations.find((c) => /idle_eyes|eyes/i.test(c.name))
    if (bodyIdle || eyeIdle) {
      mixer = new THREE.AnimationMixer(root)
      if (bodyIdle) mixer.clipAction(bodyIdle).play()
      if (eyeIdle) mixer.clipAction(eyeIdle).play()
    }

    if (reducedMotion) {
      appearT = 1
      applyBasePose()
      renderer.render(scene, camera)
    }
  }

  new GLTFLoader().load(
    modelUrl,
    (gltf) => {
      // onLoad 内部抛错不会走到 GLTFLoader 的 onError，会变成"画面上什么都不出现"。
      // 这里兜住，让组件能正常回退到静态剪影。
      try {
        onLoad(gltf)
      } catch (err) {
        console.error('[DigitalEmployee3D] 数字人资产装配失败', modelUrl, err)
        options.onError?.(err)
      }
    },
    undefined,
    (err) => {
      console.error('[DigitalEmployee3D] 数字人资产加载失败', modelUrl, err)
      options.onError?.(err)
    },
  )

  /* ═══════════════════════════════════════════════════════════════
     交互 / 动画
     ═══════════════════════════════════════════════════════════════ */
  // 指针视差挂在 window 上：整个登录页移动鼠标都会让形象转向，
  // 比只监听那一小块 canvas 更能传达"这是个 3D 物体"。
  const pointer = { x: 0, y: 0 }
  const pointerSmooth = { x: 0, y: 0 }
  const onPointerMove = (e: PointerEvent) => {
    pointer.x = (e.clientX / window.innerWidth) * 2 - 1
    pointer.y = (e.clientY / window.innerHeight) * 2 - 1
  }
  window.addEventListener('pointermove', onPointerMove, { passive: true })

  const timer = new THREE.Timer()
  let running = true

  const renderFrame = (dt: number) => {
    const t = timer.getElapsed()
    pointerSmooth.x += (pointer.x - pointerSmooth.x) * Math.min(1, dt * 3.2)
    pointerSmooth.y += (pointer.y - pointerSmooth.y) * Math.min(1, dt * 3.2)

    mixer?.update(dt)
    // 资产到位后才开始计时，避免把加载等待期"眨"掉
    if (model) updateBlink(dt)

    // 入场上浮：资产到达后 0.7s 内归位，避免硬切
    if (appearT < 1 && model) {
      appearT = Math.min(1, appearT + dt / APPEAR_SECONDS)
      const e = 1 - Math.pow(1 - appearT, 3)
      pivot.scale.setScalar(0.94 + 0.06 * e)
      pivot.position.y = (1 - e) * -0.05
    }

    // 人物：指针视差 + 明显可辨的缓慢转身/点头（幅值太小会让人误以为是一张静态图）
    pivot.rotation.y = POSE_YAW + pointerSmooth.x * 0.24 + Math.sin(t * 0.52) * 0.10
    pivot.rotation.x = -pointerSmooth.y * 0.11 + Math.sin(t * 0.37 + 1.1) * 0.026
    // 呼吸：上下浮动 + 极轻微的整体起伏，两个不同周期叠加，避免机械感
    if (appearT >= 1) {
      pivot.position.y = Math.sin(t * 1.15) * 0.012 + Math.sin(t * 0.43) * 0.005
    }

    ring1.rotation.z += dt * 0.3
    ring2.rotation.z -= dt * 0.22
    orbit.rotation.y += dt * 0.22
    backdrop.material.opacity = 0.68 + Math.sin(t * 1.2) * 0.08

    const posAttr = pGeo.attributes.position as THREE.BufferAttribute
    for (let i = 0; i < P_COUNT; i++) {
      let y = posAttr.getY(i) + pVel[i] * dt
      if (y > pMaxY) {
        const a = Math.random() * Math.PI * 2
        const r = 0.28 + Math.random() * 0.5
        posAttr.setX(i, Math.cos(a) * r)
        posAttr.setZ(i, Math.sin(a) * r)
        y = pMinY
      }
      posAttr.setY(i, y)
    }
    posAttr.needsUpdate = true

    renderer.render(scene, camera)
  }

  const tick = () => {
    if (!running) return
    timer.update()
    renderFrame(Math.min(timer.getDelta(), 0.05))
  }

  if (reducedMotion) {
    renderer.render(scene, camera)
  } else {
    renderer.setAnimationLoop(tick)
  }

  const onVisibility = () => {
    if (reducedMotion) return
    renderer.setAnimationLoop(document.hidden ? null : tick)
  }
  document.addEventListener('visibilitychange', onVisibility)

  /* ── 响应式：容器比例变化时重算取景 ── */
  const resize = () => {
    const w = container.clientWidth
    const h = container.clientHeight
    if (!w || !h) return
    renderer.setSize(w, h, true)
    camera.aspect = w / h
    placeCamera()
    if (reducedMotion) renderer.render(scene, camera)
  }
  const ro = new ResizeObserver(resize)
  ro.observe(container)
  resize()

  return {
    dispose() {
      running = false
      renderer.setAnimationLoop(null)
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('pointermove', onPointerMove)
      ro.disconnect()
      mixer?.stopAllAction()
      for (const d of disposables) d.dispose()
      scene.traverse((obj) => {
        const mesh = obj as THREE.Mesh
        if (mesh.geometry) mesh.geometry.dispose()
        const mat = mesh.material
        const list = Array.isArray(mat) ? mat : mat ? [mat] : []
        for (const m of list) {
          // 释放材质上挂的贴图（GLB 的 baseColor / normal 等），避免显存泄漏
          for (const value of Object.values(m)) {
            if (value && (value as THREE.Texture).isTexture) (value as THREE.Texture).dispose()
          }
          m.dispose()
        }
      })
      renderer.dispose()
      if (canvas.parentNode === container) container.removeChild(canvas)
    },
  }
}