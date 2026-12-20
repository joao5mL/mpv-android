package `is`.xyz.mpv

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import `is`.xyz.mpv.preferences.PreferenceActivity

/**
 * Barra de navegação inferior do tema premium (OLED + roxo elétrico).
 *
 * Uso: a activity reserva um [FrameLayout] no fim do layout (fora da área
 * rolável) e chama [attach]. A área segura (status bar / barra de voltar)
 * continua sendo responsabilidade da activity, via
 * `Utils.handleInsetsAsPadding(root)`.
 *
 * Índices das abas: 0 = Início, 1 = Mídias, 2 = Playlists, 3 = Ajustes.
 */
object PremiumNav {

    private val COLOR_BAR = Color.parseColor("#0D0D12")
    private val COLOR_BORDER = Color.parseColor("#2A153F")
    private val COLOR_ACTIVE = Color.parseColor("#B26BFF")
    private val COLOR_INDICATOR = Color.parseColor("#8B3DFF")
    private val COLOR_INACTIVE = Color.parseColor("#8A8A93")

    private data class Tab(
        val iconRes: Int,
        val labelRes: Int,
        val target: Class<out Activity>
    )

    private val TABS = listOf(
        Tab(R.drawable.ic_home_24dp, R.string.nav_home, MainActivity::class.java),
        Tab(R.drawable.ic_media_24dp, R.string.nav_media, MediaLibraryActivity::class.java),
        Tab(R.drawable.ic_playlist_24dp, R.string.nav_playlists, PlaylistsActivity::class.java),
        Tab(R.drawable.ic_settings_black_24dp, R.string.nav_settings, PreferenceActivity::class.java)
    )

    fun attach(container: FrameLayout, activity: Activity, active: Int) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()

        container.removeAllViews()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BAR)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Linha fina roxa separando a barra do conteúdo.
        root.addView(View(activity).apply {
            setBackgroundColor(COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
            )
        })

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64)
            )
        }

        TABS.forEachIndexed { index, tab ->
            val isActive = index == active
            val tint = if (isActive) COLOR_ACTIVE else COLOR_INACTIVE

            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                isFocusable = true
                contentDescription = activity.getString(tab.labelRes)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                // Ripple padrão do tema, sem esconder o fundo da barra.
                val ripple = TypedValue()
                if (activity.theme.resolveAttribute(
                        android.R.attr.selectableItemBackgroundBorderless, ripple, true
                    )
                ) {
                    setBackgroundResource(ripple.resourceId)
                }
                setOnClickListener {
                    if (index == active) return@setOnClickListener
                    val intent = Intent(activity, tab.target).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                    }
                    activity.startActivity(intent)
                }
            }

            // Indicador da aba ativa: barrinha roxa arredondada no topo da célula.
            cell.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(2).toFloat()
                    setColor(if (isActive) COLOR_INDICATOR else Color.TRANSPARENT)
                }
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(3)).apply {
                    topMargin = dp(6)
                    bottomMargin = dp(5)
                }
            })

            cell.addView(ImageView(activity).apply {
                setImageResource(tab.iconRes)
                imageTintList = ColorStateList.valueOf(tint)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            })

            cell.addView(TextView(activity).apply {
                setText(tab.labelRes)
                setTextColor(if (isActive) Color.WHITE else COLOR_INACTIVE)
                textSize = 11f
                maxLines = 1
                if (isActive) setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })

            row.addView(cell)
        }

        root.addView(row)
        container.addView(root)
    }
}
