#include "xml.h"

#include <array>

#include "expat.h"

namespace am {

XmlNode::~XmlNode() {
    std::vector<std::unique_ptr<XmlNode>> waiting = std::move(children);
    while (!waiting.empty()) {
        std::unique_ptr<XmlNode> node = std::move(waiting.back());
        waiting.pop_back();
        for (auto& child : node->children) waiting.push_back(std::move(child));
        node->children.clear();
    }
}

const char* XmlNode::attr(const char* key) const {
    for (const auto& a : attrs) {
        if (a.first == key) return a.second.c_str();
    }
    return nullptr;
}

const XmlNode* XmlNode::child(const char* childName) const {
    for (const auto& c : children) {
        if (c->name == childName) return c.get();
    }
    return nullptr;
}

namespace {
constexpr size_t kMaxDepth = 512;

struct Builder {
    std::unique_ptr<XmlNode> root;
    std::vector<XmlNode*> stack;
    XML_Parser parser = nullptr;
    const XmlChild* onChild = nullptr;
};

void XMLCALL OnStart(void* user, const XML_Char* name, const XML_Char** attrs) {
    auto* b = static_cast<Builder*>(user);
    if (b->stack.size() >= kMaxDepth) {
        XML_StopParser(b->parser, XML_FALSE);
        return;
    }
    auto node = std::make_unique<XmlNode>();
    node->name = name;
    for (int i = 0; attrs[i]; i += 2) node->attrs.emplace_back(attrs[i], attrs[i + 1]);
    XmlNode* raw = node.get();
    if (b->stack.empty()) b->root = std::move(node); else b->stack.back()->children.push_back(std::move(node));
    b->stack.push_back(raw);
}

bool OnlySpace(const char* text, int length) {
    for (int i = 0; i < length; i++) {
        const char c = text[i];
        if (c != ' ' && c != '\t' && c != '\r' && c != '\n') return false;
    }
    return true;
}

void XMLCALL OnText(void* user, const XML_Char* text, int length) {
    auto* b = static_cast<Builder*>(user);
    if (b->stack.empty() || (b->onChild && b->stack.size() <= 1)) return;
    XmlNode& node = *b->stack.back();
    if (!node.children.empty() && OnlySpace(text, length)) return;
    node.text.append(text, length);
}

void XMLCALL OnEnd(void* user, const XML_Char*) {
    auto* b = static_cast<Builder*>(user);
    if (!b->stack.empty()) {
        XmlNode& node = *b->stack.back();
        if (!node.children.empty() && !node.text.empty() && OnlySpace(node.text.data(), (int)node.text.size())) node.text.clear();
    }
    if (b->stack.size() == 2 && b->onChild) {
        (*b->onChild)(*b->root, *b->stack.back());
        b->root->children.pop_back();
    }
    if (!b->stack.empty()) b->stack.pop_back();
}

template <typename Feed>
std::unique_ptr<XmlNode> Parse(Feed feed, std::string* error, const XmlChild* onChild = nullptr) {
    Builder builder;
    builder.onChild = onChild;
    XML_Parser parser = XML_ParserCreate(nullptr);
    if (!parser) {
        if (error) *error = "could not allocate XML parser";
        return nullptr;
    }
    builder.parser = parser;
    XML_SetUserData(parser, &builder);
    XML_SetElementHandler(parser, OnStart, OnEnd);
    XML_SetCharacterDataHandler(parser, OnText);
    const bool ok = feed(parser);
    if (!ok && error && error->empty()) {
        const char* reason = XML_ErrorString(XML_GetErrorCode(parser));
        *error = std::string(reason ? reason : "could not read XML") + " at line " +
                 std::to_string(XML_GetCurrentLineNumber(parser));
    }
    XML_ParserFree(parser);
    return ok ? std::move(builder.root) : nullptr;
}
}

std::unique_ptr<XmlNode> ParseXml(const std::string& text, std::string* error) {
    return Parse([&](XML_Parser parser) {
        return XML_Parse(parser, text.data(), (int)text.size(), XML_TRUE) == XML_STATUS_OK;
    }, error);
}

std::unique_ptr<XmlNode> ParseXml(std::istream& source, std::string* error, const XmlChild& onChild) {
    return Parse([&](XML_Parser parser) {
        std::array<char, 16384> chunk;
        do {
            source.read(chunk.data(), chunk.size());
            if (source.bad() || (source.fail() && !source.eof())) return false;
            if (XML_Parse(parser, chunk.data(), (int)source.gcount(), source.eof()) != XML_STATUS_OK) return false;
        } while (!source.eof());
        return true;
    }, error, &onChild);
}

}
