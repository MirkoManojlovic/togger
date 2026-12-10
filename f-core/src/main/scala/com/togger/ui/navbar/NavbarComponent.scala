package com.togger.ui.navbar
import com.raquo.laminar.api.L._
import com.raquo.laminar.nodes.ReactiveHtmlElement
import com.togger.auth.AuthAccountFe
import com.togger.preview.PreviewConfig
import com.togger.routes.FrontendPage
import com.togger.routes.Pages._
import com.togger.routes.TgRouter
import com.togger.ui.auth.LoginRepo
import com.togger.ui.icons.TgSvgIcons
import com.togger.ui.organization.OrganizationWithProjects
import com.togger.ui.organization.TgIcons
import com.togger.ui.synccheck.SyncService
import com.togger.ui.theme.ThemeStore
import org.scalajs.dom
import org.scalajs.dom.HTMLLIElement

case class MenuLink(
  linkName: String,
  link: Binder[HtmlElement],
  linkClass: String = NavbarComponent.navLinkClass,
  selectedClass: String = NavbarComponent.selectedNavLinkClass,
  onNavigate: () => Unit = () => ()
) {

  def selected: ReactiveHtmlElement[HTMLLIElement] =
    li(linkElement.amend(cls(selectedClass)))

  private def linkElement =
    a(
      linkName,
      link,
      onClick.mapToUnit --> (_ => onNavigate())
    )

  def deselected: ReactiveHtmlElement[HTMLLIElement] =
    li(linkElement.amend(cls(linkClass)))

}

class NavbarComponent(
  router: TgRouter[FrontendPage],
  logout: Logout[FrontendPage],
  loginRepo: LoginRepo,
  themeStore: ThemeStore,
  organizations: Signal[Seq[OrganizationWithProjects]],
  collapsed: Signal[Boolean],
  syncService: SyncService,
  previewConfig: PreviewConfig = PreviewConfig.disabled,
  onResetPreview: () => Unit = () => ()
) {

  private lazy val syncButton = new SyncButton(syncService)

  private lazy val themeToggleButton = new ThemeToggleButton(themeStore)

  private lazy val projectNavMenu = new ProjectNavMenu(router, organizations)

  private val userMenuOpen: Var[Boolean] = Var(false)

  private val closeUserMenu = Observer[Unit](_ => userMenuOpen.set(false))

  private val accountSignal: Signal[Option[AuthAccountFe]] = loginRepo.authenticatedSignal

  private val initialsSignal: Signal[Option[String]] =
    accountSignal.map(_.flatMap { account =>
      val letters =
        account.firstName.flatMap(_.trim.headOption).toSeq ++ account.lastName.flatMap(_.trim.headOption).toSeq
      Option.when(letters.nonEmpty)(letters.map(_.toUpper).mkString)
    })

  private val organizationMenuLink = MenuLink("Organizations", router.navigateTo(ShowAllOrganizationsPage()))

  private val settingsMenuOpen: Var[Boolean] = Var(false)

  private val closeSettingsMenu = Observer[Unit](_ => settingsMenuOpen.set(false))

  private def settingsMenuItem(selected: Boolean): ReactiveHtmlElement[HTMLLIElement] =
    li(
      cls("relative"),
      button(
        `type`("button"),
        cls(if (selected) NavbarComponent.selectedNavLinkClass else NavbarComponent.navLinkClass, "cursor-pointer"),
        aria.expanded <-- settingsMenuOpen.signal,
        "Settings",
        onClick.stopPropagation.mapToUnit --> (_ => settingsMenuOpen.update(isOpen => !isOpen))
      ),
      child <-- settingsMenuOpen.signal.map(isOpen => if (isOpen) settingsMenuPopover else emptyNode)
    )

  private def settingsMenuPopover =
    div(
      cls(NavbarComponent.dropdownPanelClass),
      onMountBind { ctx =>
        val rootNode = ctx.thisNode.ref

        documentEvents(_.onClick)
          .filter(event => !rootNode.contains(event.target.asInstanceOf[dom.Node]))
          .mapToUnit --> closeSettingsMenu
      },
      onMountBind(_ => documentEvents(_.onKeyDown).filter(_.key == "Escape").mapToUnit --> closeSettingsMenu),
      ul(
        cls("p-2 text-sm text-body font-medium"),
        Seq(
          "Sync" -> SyncCheckSettingsPage,
          "Prompt templates" -> ShowAllTgPromptTemplatesPage(),
          "AI actions" -> ShowAllTgAiActionsPage(),
          "MCP" -> McpSettingsPage,
          "Updates" -> UpdaterSettingsPage,
          "Desktop" -> DesktopSettingsPage,
          "Backend status" -> BackendStatusPage,
          "Accounts" -> ShowAllAccountsPage()
        ).map { case (label, page) =>
          li(
            a(
              cls(NavbarComponent.dropdownItemClass),
              label,
              router.navigateTo(page),
              onClick.mapToUnit --> closeSettingsMenu
            )
          )
        } ++ resetPreviewItem
      )
    )

  private def resetPreviewItem: Seq[HtmlElement] =
    if (previewConfig.enabled)
      Seq(
        li(
          a(
            cls(NavbarComponent.dropdownItemClass, "cursor-pointer"),
            "Reset preview data",
            onClick.mapToUnit --> { _ =>
              settingsMenuOpen.set(false)
              onResetPreview()
            }
          )
        )
      )
    else Seq.empty

  private val passwordMenuLink =
    MenuLink(
      "Change Password",
      router.navigateTo(ChangePasswordPage),
      linkClass = NavbarComponent.dropdownItemClass,
      selectedClass = NavbarComponent.dropdownItemSelectedClass,
      onNavigate = () => userMenuOpen.set(false)
    )

  private val accountInfoMenuLink =
    MenuLink(
      "Account Information",
      router.navigateTo(ChangeAccountInfoPage),
      linkClass = NavbarComponent.dropdownItemClass,
      selectedClass = NavbarComponent.dropdownItemSelectedClass,
      onNavigate = () => userMenuOpen.set(false)
    )

  private val logoutElement =
    li(
      logout.logoutButton.amend(
        cls(NavbarComponent.dropdownItemClass),
        onClick.mapToUnit --> (_ => userMenuOpen.set(false))
      )
    )

  case class NavbarItems(
    organization: ReactiveHtmlElement[HTMLLIElement],
    settings: ReactiveHtmlElement[HTMLLIElement],
    accountInfo: ReactiveHtmlElement[HTMLLIElement],
    changePassword: ReactiveHtmlElement[HTMLLIElement],
    logout: ReactiveHtmlElement[HTMLLIElement]
  ) {

    def selectItem(page: FrontendPage): NavbarItems = {
      page match {
        case ChangePasswordPage    => NavbarItems.changePasswordSelected
        case ChangeAccountInfoPage => NavbarItems.accountInfoSelected
        case CreateOrganizationPage | ShowAllOrganizationsPage(_) | EditOrganizationPage(_) |
            SearchProjectsByLabelPage | CreateProjectLabelPage | ShowAllProjectLabelsPage(_) | EditProjectLabelPage(
              _
            ) =>
          NavbarItems.organizationSelected
        case SyncCheckSettingsPage | McpSettingsPage | UpdaterSettingsPage | DesktopSettingsPage | BackendStatusPage |
            ShowAllAccountsPage(
              _
            ) | EditAccountPage(
              _
            ) | CreateTgPromptTemplatePage | ShowAllTgPromptTemplatesPage(_) | EditTgPromptTemplatePage(_) |
            CreateTgAiActionPage | ShowAllTgAiActionsPage(_) | EditTgAiActionPage(_) | TgAiActionDefaultsPage =>
          NavbarItems.settingsSelected
        case _ => NavbarItems.allDeselected
      }
    }
  }

  object NavbarItems {
    lazy val allDeselected: NavbarItems =
      NavbarItems(
        organization = organizationMenuLink.deselected,
        settings = settingsMenuItem(selected = false),
        accountInfo = accountInfoMenuLink.deselected,
        changePassword = passwordMenuLink.deselected,
        logout = logoutElement
      )

    lazy val accountInfoSelected: NavbarItems =
      NavbarItems.allDeselected.copy(accountInfo = accountInfoMenuLink.selected)

    lazy val changePasswordSelected: NavbarItems =
      NavbarItems.allDeselected.copy(changePassword = passwordMenuLink.selected)

    lazy val organizationSelected: NavbarItems =
      NavbarItems.allDeselected.copy(organization = organizationMenuLink.selected)

    lazy val settingsSelected: NavbarItems =
      NavbarItems.allDeselected.copy(settings = settingsMenuItem(selected = true))
  }

  val element =
    div(
      navTag(
        cls("fixed top-0 z-50 w-full bg-neutral-primary-soft border-b border-default"),
        div(
          cls("px-3 lg:px-5 lg:pl-3"),
          div(
            cls("flex items-center justify-between h-14"),
            div(
              cls("flex items-center justify-start rtl:justify-end"),
              div(
                cls(
                  "flex items-center sm:shrink-0 sm:overflow-hidden whitespace-nowrap transition-[width] duration-200"
                ),
                cls <-- collapsed.map(isCollapsed => if (isCollapsed) "sm:w-16" else "sm:w-64"),
                mobileSidebarButton,
                a(
                  cls("flex items-center ms-2"),
                  TgSvgIcons.tgIconLogo,
                  div(
                    cls("flex flex-col"),
                    cls <-- collapsed.map(isCollapsed => if (isCollapsed) "sm:hidden" else ""),
                    span(cls("self-center ms-3 text-lg text-heading font-semibold whitespace-nowrap"), "Togger"),
                    previewBuildInfo
                  ),
                  router.navigateTo(HomePage)
                )
              ),
              projectNavMenu.element
            ),
            div(
              cls("flex items-center"),
              ul(
                cls("flex items-center font-medium"),
                children <-- router.currentPageSignal.map(page =>
                  Seq(
                    NavbarItems.allDeselected.selectItem(page).organization,
                    NavbarItems.allDeselected.selectItem(page).settings
                  )
                )
              ),
              div(cls("flex items-center ms-3 gap-2"), syncButton.element, themeToggleButton.element, userMenu)
            )
          )
        )
      )
    )

  /** Only in frontend preview mode: tells which build the locally stored preview data belongs to. */
  private lazy val previewBuildInfo: Modifier[HtmlElement] =
    if (previewConfig.enabled)
      span(
        cls("ms-3 text-xs text-fg-brand whitespace-nowrap"),
        title("Frontend preview mode: data is stored in this browser only"),
        s"Preview mode ${previewConfig.buildId}"
      )
    else emptyNode

  /** Relocated from the sidebar unchanged, including its commented out drawer attributes: below `sm` the sidebar is
    * translated off screen and nothing toggles it back, exactly as before.
    */
  private lazy val mobileSidebarButton =
    button(
//        data-drawer-target="logo-sidebar"
//        data-drawer-toggle="logo-sidebar"
//          aria-controls="logo-sidebar"
      `type`("button"),
      cls(
        "sm:hidden text-heading bg-transparent box-border border border-transparent hover:bg-neutral-secondary-medium focus:ring-4 focus:ring-neutral-tertiary font-medium leading-5 rounded-base text-sm p-2 focus:outline-none"
      ),
      span(cls("sr-only"), "Open sidebar"),
      svg.svg(
        svg.className("w-6 h-6"),
        svg.width("24"),
        svg.height("24"),
        svg.fill("none"),
        svg.viewBox("0 0 24 24"),
        svg.path(
          svg.stroke("currentColor"),
          svg.strokeLineCap("round"),
          svg.strokeWidth("2"),
          svg.d("M5 7h14M5 12h14M5 17h10")
        )
      )
    )

  private lazy val userMenu =
    div(
      cls("relative"),
      avatarButton,
      child <-- userMenuOpen.signal.map(isOpen => if (isOpen) userMenuPopover else emptyNode)
    )

  private lazy val avatarButton =
    button(
      `type`("button"),
      cls(NavbarComponent.avatarButtonClass),
      aria.expanded <-- userMenuOpen.signal,
      title("Open user menu"),
      span(cls("sr-only"), "Open user menu"),
      child <-- initialsSignal.map {
        case Some(initials) => span(initials)
        case None           => span(TgIcons.userIcon("w-4 h-4"))
      },
      onClick.stopPropagation.mapToUnit --> (_ => userMenuOpen.update(isOpen => !isOpen))
    )

  private def userMenuPopover =
    div(
      cls(NavbarComponent.dropdownPanelClass),
      onMountBind { ctx =>
        val rootNode = ctx.thisNode.ref

        documentEvents(_.onClick)
          .filter(event => !rootNode.contains(event.target.asInstanceOf[dom.Node]))
          .mapToUnit --> closeUserMenu
      },
      onMountBind { _ =>
        documentEvents(_.onKeyDown).filter(_.key == "Escape").mapToUnit --> closeUserMenu
      },
      identityHeader,
      ul(
        cls("p-2 text-sm text-body font-medium"),
        children <-- router.currentPageSignal.map { page =>
          val items = NavbarItems.allDeselected.selectItem(page)
          Seq(items.accountInfo, items.changePassword, items.logout)
        }
      )
    )

  private def identityHeader =
    child <-- accountSignal.map {
      case Some(account) if account.email.nonEmpty || account.firstName.nonEmpty =>
        div(
          cls("px-4 py-3 border-b border-default-medium"),
          p(cls("text-sm font-medium text-heading"), fullName(account)),
          account.email.map(email => p(cls("text-sm text-body truncate"), email))
        )
      case _ => emptyNode
    }

  private def fullName(account: AuthAccountFe): String =
    Seq(account.firstName, account.lastName).flatten.map(_.trim).filter(_.nonEmpty).mkString(" ")

}

object NavbarComponent {
  val navLinkClass: String =
    "block px-3 py-2 text-body rounded-base hover:bg-neutral-tertiary hover:text-fg-brand"
  val selectedNavLinkClass: String =
    "block px-3 py-2 text-fg-brand bg-neutral-tertiary rounded-base"
  val dropdownItemClass: String =
    "inline-flex items-center w-full p-2 text-body rounded-base hover:bg-neutral-tertiary-medium hover:text-heading cursor-pointer"
  val dropdownItemSelectedClass: String =
    "inline-flex items-center w-full p-2 text-fg-brand bg-neutral-tertiary rounded-base"
  val avatarButtonClass: String =
    "flex items-center justify-center w-8 h-8 rounded-full border border-default bg-neutral-secondary-medium " +
      "text-sm font-medium text-heading hover:bg-neutral-tertiary-medium focus:outline-none focus:ring-2 " +
      "focus:ring-brand cursor-pointer"
  val dropdownPanelClass: String =
    "absolute right-0 top-full mt-2 z-50 w-56 bg-neutral-primary-medium border border-default-medium " +
      "rounded-base shadow-lg"
}
