package com.anytypeio.anytype

import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import com.anytypeio.anytype.core_models.LocalApiApp
import anytype.ResponseEvent
import anytype.Rpc
import anytype.model.Block
import anytype.model.DeviceStatus
import anytype.model.Range
import com.anytypeio.anytype.core_models.BlockSplitMode
import com.anytypeio.anytype.core_models.Command
import com.anytypeio.anytype.core_models.DeviceKind
import com.anytypeio.anytype.core_models.Position
import com.anytypeio.anytype.core_models.Relations
import com.anytypeio.anytype.core_models.primitives.SpaceId
import com.anytypeio.anytype.core_models.primitives.TypeKey
import com.anytypeio.anytype.middleware.interactor.Middleware
import com.anytypeio.anytype.middleware.interactor.MiddlewareFactory
import com.anytypeio.anytype.middleware.service.MiddlewareService
import com.anytypeio.anytype.test_utils.MockDataFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions

typealias CFields = com.anytypeio.anytype.core_models.Block.Fields
typealias CBlockFileType = com.anytypeio.anytype.core_models.Block.Content.File.Type
typealias CBlockPrototypeText = com.anytypeio.anytype.core_models.Block.Prototype.Text
typealias CBlockStyle = com.anytypeio.anytype.core_models.Block.Content.Text.Style

class MiddlewareTest {

    @Mock
    lateinit var service: MiddlewareService

    private lateinit var middleware: Middleware

    private val factory = MiddlewareFactory()

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        middleware = Middleware(
            service = service,
            factory = factory,
            logger =  mock(),
            protobufConverter = mock(),
            threadInfo = mock()
        )
    }

    @Test
    fun `should send the device model and the phone kind with the initial parameters`() {
        service.stub {
            on { setInitialParams(any()) } doReturn Rpc.Initial.SetParameters.Response()
        }

        middleware.metricsSetParameters(
            Command.SetInitialParams(
                version = "0.50.7",
                platform = "android",
                workDir = "/data/files",
                defaultLogLevel = "*=WARN",
                deviceModel = "Nothing Phone (2a)",
                deviceKind = DeviceKind.PHONE
            )
        )

        verify(service, times(1)).setInitialParams(
            Rpc.Initial.SetParameters.Request(
                platform = "android",
                version = "0.50.7",
                workdir = "/data/files",
                logLevel = "*=WARN",
                deviceModel = "Nothing Phone (2a)",
                deviceKind = DeviceStatus.Kind.Phone
            )
        )
    }

    @Test
    fun `should send the tablet kind with the initial parameters`() {
        service.stub {
            on { setInitialParams(any()) } doReturn Rpc.Initial.SetParameters.Response()
        }

        middleware.metricsSetParameters(
            Command.SetInitialParams(
                version = "0.50.7",
                platform = "android",
                workDir = "/data/files",
                defaultLogLevel = "*=WARN",
                deviceModel = "Galaxy Tab S9",
                deviceKind = DeviceKind.TABLET
            )
        )

        verify(service, times(1)).setInitialParams(
            Rpc.Initial.SetParameters.Request(
                platform = "android",
                version = "0.50.7",
                workdir = "/data/files",
                logLevel = "*=WARN",
                deviceModel = "Galaxy Tab S9",
                deviceKind = DeviceStatus.Kind.Tablet
            )
        )
    }

    @Test
    fun `should call account-stop method when logging out`() {

        // SETUP

        val request = Rpc.Account.Stop.Request()

        service.stub {
            on { accountStop(request) } doReturn Rpc.Account.Stop.Response()
        }

        // TESTING

        middleware.accountStop(false)

        verify(service, times(1)).accountStop(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request to create new document and return pair of ids`() {

        // SETUP

        val templateId = MockDataFactory.randomUuid()
        val spaceId = MockDataFactory.randomUuid()

        val typeKey = TypeKey(MockDataFactory.randomUuid())

        val command = Command.CreateBlockLinkWithObject(
            context = MockDataFactory.randomUuid(),
            target = MockDataFactory.randomUuid(),
            position = Position.INNER,
            template = templateId,
            prefilled = emptyMap(),
            internalFlags = listOf(),
            type = typeKey,
            space = spaceId
        )

        val response = Rpc.BlockLink.CreateWithObject.Response(
            blockId = MockDataFactory.randomUuid(),
            targetId = MockDataFactory.randomUuid(),
            event = ResponseEvent()
        )

        val request = Rpc.BlockLink.CreateWithObject.Request(
            contextId = command.context,
            targetId = command.target,
            position = Block.Position.Inner,
            details = mapOf<String, Any?>(),
            templateId = templateId,
            objectTypeUniqueKey = typeKey.key,
            spaceId = spaceId,
            block = Block(
                link = Block.Content.Link(
                    style = Block.Content.Link.Style.Page,
                    cardStyle = Block.Content.Link.CardStyle.Card,
                    iconSize = Block.Content.Link.IconSize.SizeSmall
                )
            )
        )

        service.stub {
            on { blockLinkCreateWithObject(any()) } doReturn response
        }

        // TESTING

        val (block, target) = middleware.blockLinkCreateWithObject(command)

        verify(service, times(1)).blockLinkCreateWithObject(request)

        assertEquals(
            expected = response.blockId,
            actual = block
        )

        assertEquals(
            expected = response.targetId,
            actual = target
        )
    }

    @Test
    fun `should create request to create new document with name`() {

        // SETUP

        val name = MockDataFactory.randomString()

        val typeKey = TypeKey(MockDataFactory.randomUuid())
        val spaceId = MockDataFactory.randomUuid()

        val command = Command.CreateBlockLinkWithObject(
            context = MockDataFactory.randomUuid(),
            target = MockDataFactory.randomUuid(),
            position = Position.INNER,
            template = null,
            prefilled = buildMap { put(Relations.NAME, name) },
            internalFlags = listOf(),
            type = typeKey,
            space = spaceId
        )

        val response = Rpc.BlockLink.CreateWithObject.Response(
            blockId = MockDataFactory.randomUuid(),
            targetId = MockDataFactory.randomUuid(),
            event = ResponseEvent()
        )

        val request = Rpc.BlockLink.CreateWithObject.Request(
            contextId = command.context,
            targetId = command.target,
            position = Block.Position.Inner,
            details = buildMap { put(Relations.NAME, name) },
            objectTypeUniqueKey = typeKey.key,
            spaceId = spaceId,
            block = Block(
                link = Block.Content.Link(
                    style = Block.Content.Link.Style.Page,
                    cardStyle = Block.Content.Link.CardStyle.Card,
                    iconSize = Block.Content.Link.IconSize.SizeSmall
                )
            )
        )

        service.stub {
            on { blockLinkCreateWithObject(any()) } doReturn response
        }

        // TESTING

        val (block, target) = middleware.blockLinkCreateWithObject(command)

        verify(service, times(1)).blockLinkCreateWithObject(request)

        assertEquals(
            expected = response.blockId,
            actual = block
        )

        assertEquals(
            expected = response.targetId,
            actual = target
        )
    }

    @Test
    fun `should create a request for replacing target block and return id of the new block`() {

        // SETUP

        val command = Command.Replace(
            context = MockDataFactory.randomUuid(),
            target = MockDataFactory.randomUuid(),
            prototype = CBlockPrototypeText(
                style = CBlockStyle.NUMBERED
            )
        )

        val response = Rpc.Block.Create.Response(
            blockId = MockDataFactory.randomUuid(),
            event = ResponseEvent()
        )

        val model = Block(
            text = Block.Content.Text(
                style = Block.Content.Text.Style.Numbered
            )
        )

        val request = Rpc.Block.Create.Request(
            contextId = command.context,
            targetId = command.target,
            position = Block.Position.Replace,
            block = model
        )

        service.stub {
            on { blockCreate(any()) } doReturn response
        }

        // TESTING

        val result = middleware.blockReplace(command)

        verify(service, times(1)).blockCreate(request)

        assertEquals(
            expected = response.blockId,
            actual = result.first
        )

        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should set emoji icon by updating document details`() {

        // SETUP

        val command = Command.SetDocumentEmojiIcon(
            context = MockDataFactory.randomUuid(),
            emoji = MockDataFactory.randomString()
        )

        val response = Rpc.Object.SetDetails.Response(event = ResponseEvent())

        val emojiIconKey = "iconEmoji"
        val imageIconKey = "iconImage"

        val emojiValue = command.emoji

        val emojiDetail = anytype.model.Detail(
            key = emojiIconKey, value_ = emojiValue
        )

        val imageDetail = anytype.model.Detail(
            key = imageIconKey,
            value_ = ""
        )

        val request = Rpc.Object.SetDetails.Request(
            contextId = command.context,
            details = listOf(emojiDetail, imageDetail)
        )

        service.stub {
            on { objectSetDetails(any()) } doReturn response
        }

        // TESTING

        middleware.objectSetEmojiIcon(command)

        verify(service, times(1)).objectSetDetails(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should set image icon by updating document details`() {

        // SETUP

        val command = Command.SetDocumentImageIcon(
            context = MockDataFactory.randomUuid(),
            id = MockDataFactory.randomUuid()
        )

        val response = Rpc.Object.SetDetails.Response(event = ResponseEvent())

        val imageIconKey = "iconImage"

        val imageIconValue = command.id

        val imageIconDetail = anytype.model.Detail(imageIconKey, imageIconValue)

        val emojiIconKey = "iconEmoji"

        val emojiIconDetail = anytype.model.Detail(key = emojiIconKey, value_ = "")

        val request = Rpc.Object.SetDetails.Request(
            contextId = command.context,
            details = listOf(imageIconDetail, emojiIconDetail)
        )

        service.stub {
            on { objectSetDetails(any()) } doReturn response
        }

        // TESTING

        middleware.objectSetImageIcon(command)

        verify(service, times(1)).objectSetDetails(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should set document title by updating document details`() {

        // SETUP

        val command = Command.UpdateTitle(
            context = MockDataFactory.randomUuid(),
            title = MockDataFactory.randomString()
        )

        val response = Rpc.Object.SetDetails.Response()

        val key = "name"

        val value = command.title

        val details = anytype.model.Detail(key, value)

        val request = Rpc.Object.SetDetails.Request(
            contextId = command.context,
            details = listOf(details)
        )

        service.stub {
            on { objectSetDetails(any()) } doReturn response
        }

        // TESTING

        middleware.objectSetTitle(command)

        verify(service, times(1)).objectSetDetails(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should update text style for several blocks`() {

        // SETUP

        val command = Command.UpdateStyle(
            context = MockDataFactory.randomString(),
            style = CBlockStyle.CHECKBOX,
            targets = listOf(
                MockDataFactory.randomString(),
                MockDataFactory.randomString()
            )
        )

        val request = Rpc.BlockText.ListSetStyle.Request(
            contextId = command.context,
            blockIds = command.targets,
            style = Block.Content.Text.Style.Checkbox
        )

        service.stub {
            on { blockTextListSetStyle(request) } doReturn
                    Rpc.BlockText.ListSetStyle.Response(
                        event = ResponseEvent()
                    )
        }

        // TESTING

        assertTrue { request.blockIds.size == 2 }
        assertTrue { request.blockIds[0] == command.targets[0] }
        assertTrue { request.blockIds[1] == command.targets[1] }

        middleware.blockTextListSetStyle(command)

        verify(service, times(1)).blockTextListSetStyle(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for dnd inside home dashboard`() {

        // SETUP

        val context = MockDataFactory.randomUuid()

        val command = Command.Move(
            ctx = context,
            targetContextId = context,
            blockIds = listOf(MockDataFactory.randomUuid()),
            targetId = MockDataFactory.randomUuid(),
            position = Position.TOP
        )

        val position = Block.Position.Top

        val request = Rpc.Block.ListMoveToExistingObject.Request(
            contextId = command.ctx,
            targetContextId = command.ctx,
            position = position,
            blockIds = command.blockIds,
            dropTargetId = command.targetId
        )

        service.stub {
            on { blockListMoveToExistingObject(request) } doReturn  Rpc.Block.ListMoveToExistingObject.Response(event = ResponseEvent())
        }

        // TESTING

        middleware.blockListMoveToExistingObject(command)

        verify(service, times(1)).blockListMoveToExistingObject(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for clipboard pasting`() {

        // SETUP

        val context = MockDataFactory.randomUuid()

        val command = Command.Paste(
            context = context,
            focus = MockDataFactory.randomUuid(),
            selected = listOf(MockDataFactory.randomUuid(), MockDataFactory.randomUuid()),
            range = 0..5,
            text = MockDataFactory.randomString(),
            html = MockDataFactory.randomString(),
            blocks = emptyList()
        )

        val range = Range(0, 5)

        val request = Rpc.Block.Paste.Request(
            contextId = command.context,
            focusedBlockId = command.focus,
            textSlot = command.text,
            htmlSlot = command.html.orEmpty(),
            selectedTextRange = range,
            selectedBlockIds = command.selected
        )

        service.stub {
            on { blockPaste(request) } doReturn Rpc.Block.Paste.Response(event = ResponseEvent())
        }

        // TESTING

        middleware.blockPaste(command)

        verify(service, times(1)).blockPaste(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for splitting`() {

        // SETUP

        val context = MockDataFactory.randomUuid()

        val command = Command.Split(
            context = context,
            range = MockDataFactory.randomInt()..MockDataFactory.randomInt(),
            style = CBlockStyle.CHECKBOX,
            target = MockDataFactory.randomUuid(),
            mode = BlockSplitMode.BOTTOM
        )

        val request = Rpc.Block.Split.Request(
            range = Range(command.range.first, command.range.last),
            style = Block.Content.Text.Style.Checkbox,
            contextId = context,
            blockId = command.target,
            mode = Rpc.Block.Split.Request.Mode.BOTTOM
        )

        service.stub {
            on { blockSplit(request) } doReturn Rpc.Block.Split.Response(event = ResponseEvent())
        }

        // TESTING

        middleware.blockSplit(command)

        verify(service, times(1)).blockSplit(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for uploading file as picture`() {

        // SETUP

        val path = MockDataFactory.randomString()

        val command = Command.UploadFile(
            path = path,
            type = CBlockFileType.IMAGE,
            space = SpaceId(MockDataFactory.randomUuid())
        )

        val request = Rpc.File.Upload.Request(
            localPath = path,
            type = Block.Content.File.Type.Image,
            spaceId = command.space.id
        )

        service.stub {
            on { fileUpload(request) } doReturn Rpc.File.Upload.Response()
        }

        // TESTING

        middleware.fileUpload(command)

        verify(service, times(1)).fileUpload(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for uploading file as file`() {

        // SETUP

        val path = MockDataFactory.randomString()

        val command = Command.UploadFile(
            path = path,
            type = CBlockFileType.FILE,
            space = SpaceId(MockDataFactory.randomUuid())
        )

        val request = Rpc.File.Upload.Request(
            localPath = path,
            type = Block.Content.File.Type.File,
            spaceId = command.space.id
        )

        service.stub {
            on { fileUpload(request) } doReturn Rpc.File.Upload.Response()
        }

        // TESTING

        middleware.fileUpload(command)

        verify(service, times(1)).fileUpload(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for uploading file as video`() {

        // SETUP

        val path = MockDataFactory.randomString()

        val command = Command.UploadFile(
            path = path,
            type = CBlockFileType.VIDEO,
            space = SpaceId(MockDataFactory.randomUuid())
        )

        val request = Rpc.File.Upload.Request(
            localPath = path,
            type = Block.Content.File.Type.Video,
            spaceId = command.space.id
        )

        service.stub {
            on { fileUpload(request) } doReturn Rpc.File.Upload.Response()
        }

        // TESTING

        middleware.fileUpload(command)

        verify(service, times(1)).fileUpload(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `should create request for setting block fields`() {

        // SETUP

        val ctx = MockDataFactory.randomUuid()

        val block1 = MockDataFactory.randomUuid()
        val block2 = MockDataFactory.randomUuid()

        val command = Command.SetFields(
            context = ctx,
            fields = listOf(
                Pair(
                    block1,
                    CFields(
                        map = mutableMapOf(
                            "lang" to "kotlin"
                        )
                    )
                ),
                Pair(
                    block2,
                    CFields(
                        map = mutableMapOf(
                            "lang" to "python"
                        )
                    )
                )
            )
        )

        val fields = listOf(
            Rpc.Block.ListSetFields.Request.BlockField(
                blockId = block1,
                fields = mapOf("lang" to "kotlin")
            ),
            Rpc.Block.ListSetFields.Request.BlockField(
                blockId = block2,
                fields = mapOf("lang" to "python")
            )
        )

        val request = Rpc.Block.ListSetFields.Request(
            contextId = ctx,
            blockFields = fields
        )

        service.stub {
            on { blockListSetFields(request) } doReturn Rpc.Block.ListSetFields.Response(event = ResponseEvent())
        }

        // TESTING

        middleware.blockListSetFields(command)

        verify(service, times(1)).blockListSetFields(request)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `json api address change returns the bound address, or null when closing`() {
        val open = Rpc.Account.ChangeJsonApiAddr.Request(listenAddr = "127.0.0.1:0")
        val close = Rpc.Account.ChangeJsonApiAddr.Request(listenAddr = "")
        service.stub {
            on { accountChangeJsonApiAddr(open) } doReturn Rpc.Account.ChangeJsonApiAddr.Response(
                status = anytype.Event.Account.JsonApiStatus(success = true, listenAddr = "127.0.0.1:4242")
            )
            on { accountChangeJsonApiAddr(close) } doReturn Rpc.Account.ChangeJsonApiAddr.Response()
        }

        assertEquals("127.0.0.1:4242", middleware.accountChangeJsonApiAddr("127.0.0.1:0"))
        assertNull(middleware.accountChangeJsonApiAddr(""))
    }

    @Test
    fun `json api address change throws when heart could not bind`() {
        val request = Rpc.Account.ChangeJsonApiAddr.Request(listenAddr = "127.0.0.1:0")
        service.stub {
            on { accountChangeJsonApiAddr(request) } doReturn Rpc.Account.ChangeJsonApiAddr.Response(
                status = anytype.Event.Account.JsonApiStatus(success = false, listenAddr = "127.0.0.1:0", error = "in use")
            )
        }

        assertFailsWith<IllegalStateException> { middleware.accountChangeJsonApiAddr("127.0.0.1:0") }
    }

    @Test
    fun `local api apps are listed`() {
        service.stub {
            on { accountLocalLinkListApps(Rpc.Account.LocalLink.ListApps.Request()) } doReturn
                Rpc.Account.LocalLink.ListApps.Response(
                    app = listOf(anytype.model.Account.Auth.AppInfo(appHash = "h", appName = "n", appKey = "k", createdAt = 42, lastUsedAt = 1700000000))
                )
        }

        assertEquals(listOf(LocalApiApp("h", "n", "k", 42, 1700000000L)), middleware.accountLocalLinkListApps())
    }

    @Test
    fun `local api app creation sends the scope and grant`() {
        fun request(grant: anytype.model.Account.Auth.AppGrant) = Rpc.Account.LocalLink.CreateApp.Request(
            app = anytype.model.Account.Auth.AppInfo(
                appName = "client",
                scope = anytype.model.Account.Auth.LocalApiScope.JsonAPI,
                grant = grant
            )
        )
        val all = request(anytype.model.Account.Auth.AppGrant(allSpaces = true, perm = anytype.model.Account.Auth.AppGrant.Perm.ReadWrite))
        val some = request(
            anytype.model.Account.Auth.AppGrant(spaceIds = listOf("s1"), allSpaces = false, perm = anytype.model.Account.Auth.AppGrant.Perm.Read)
        )
        service.stub {
            on { accountLocalLinkCreateApp(all) } doReturn Rpc.Account.LocalLink.CreateApp.Response(appKey = "k1")
            on { accountLocalLinkCreateApp(some) } doReturn Rpc.Account.LocalLink.CreateApp.Response(appKey = "k2")
        }

        assertEquals("k1", middleware.accountLocalLinkCreateApp("client", readWrite = true, spaceIds = null))
        assertEquals("k2", middleware.accountLocalLinkCreateApp("client", readWrite = false, spaceIds = listOf("s1")))
        assertFailsWith<IllegalArgumentException> {
            middleware.accountLocalLinkCreateApp("client", readWrite = true, spaceIds = emptyList())
        }
    }

    @Test
    fun `local api app revoke calls heart`() {
        val request = Rpc.Account.LocalLink.RevokeApp.Request(appHash = "h")
        service.stub {
            on { accountLocalLinkRevokeApp(request) } doReturn Rpc.Account.LocalLink.RevokeApp.Response()
        }

        middleware.accountLocalLinkRevokeApp("h")

        verify(service).accountLocalLinkRevokeApp(request)
    }

    @Test
    fun `updateApp sends grant with allSpaces when spaceIds null`() {
        val request = Rpc.Account.LocalLink.UpdateApp.Request(
            appHash = "h",
            grant = anytype.model.Account.Auth.AppGrant(
                allSpaces = true,
                perm = anytype.model.Account.Auth.AppGrant.Perm.ReadWrite
            )
        )
        service.stub {
            on { accountLocalLinkUpdateApp(request) } doReturn Rpc.Account.LocalLink.UpdateApp.Response()
        }

        middleware.accountLocalLinkUpdateApp("h", readWrite = true, spaceIds = null)

        val captor = argumentCaptor<Rpc.Account.LocalLink.UpdateApp.Request>()
        verify(service).accountLocalLinkUpdateApp(captor.capture())
        assertEquals("h", captor.firstValue.appHash)
        assertEquals(true, captor.firstValue.grant?.allSpaces)
        assertEquals(emptyList<String>(), captor.firstValue.grant?.spaceIds)
        assertEquals(anytype.model.Account.Auth.AppGrant.Perm.ReadWrite, captor.firstValue.grant?.perm)
    }

    @Test
    fun `updateApp sends space list and read-only perm`() {
        val request = Rpc.Account.LocalLink.UpdateApp.Request(
            appHash = "h",
            grant = anytype.model.Account.Auth.AppGrant(
                spaceIds = listOf("s1", "s2"),
                allSpaces = false,
                perm = anytype.model.Account.Auth.AppGrant.Perm.Read
            )
        )
        service.stub {
            on { accountLocalLinkUpdateApp(request) } doReturn Rpc.Account.LocalLink.UpdateApp.Response()
        }

        middleware.accountLocalLinkUpdateApp("h", readWrite = false, spaceIds = listOf("s1", "s2"))

        verify(service).accountLocalLinkUpdateApp(request)
        assertFailsWith<IllegalArgumentException> {
            middleware.accountLocalLinkUpdateApp("h", readWrite = true, spaceIds = emptyList())
        }
    }

    @Test
    fun `listApps maps lastUsedAt`() {
        service.stub {
            on { accountLocalLinkListApps(Rpc.Account.LocalLink.ListApps.Request()) } doReturn
                Rpc.Account.LocalLink.ListApps.Response(
                    app = listOf(anytype.model.Account.Auth.AppInfo(appHash = "h", lastUsedAt = 1700000000))
                )
        }

        assertEquals(1700000000L, middleware.accountLocalLinkListApps().single().lastUsedAt)
    }
}
